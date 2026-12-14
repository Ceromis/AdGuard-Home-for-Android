// Android DNS per-UID isolation probe. Only .example.com is served on loopback.
#include <arpa/inet.h>
#include <netdb.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <stdint.h>
#include <strings.h>
static int listener(int port) {
    int s=socket(AF_INET,SOCK_DGRAM,0);
    struct sockaddr_in a={.sin_family=AF_INET,.sin_port=htons(port),.sin_addr.s_addr=htonl(INADDR_LOOPBACK)};
    if (bind(s,(void*)&a,sizeof(a))) {perror("bind");exit(1);}
    return s;
}
static void answer(int fd,int allow) {
    unsigned char buf[1536];
    struct sockaddr_in src;
    socklen_t size=sizeof(src);
    int n=recvfrom(fd,buf,1400,0,(void*)&src,&size);
    if(n<17 || buf[5]!=1 || buf[4]!=0 || buf[2]&128) return;
    int k=12;
    while(k<n && buf[k] && buf[k]<=63) k+=1+buf[k];
    if(k+5>n || k<24 || strncasecmp((char*)buf+k-12,"\7example\3com",12) || buf[k]!=0) return;
    int t=buf[k+2];
    if(buf[k+1] || (t!=1 && t!=28))return;
    int len=t==1?4:16;
    buf[2]=0x81;buf[3]=0x80;buf[7]=1;
    memset(buf+8,0,4);
    int off=k+5;
    unsigned char rr[]={192,12,0,t,0,1,0,0,0,60,0,len};
    memcpy(buf+off,rr,sizeof(rr)); off+=sizeof(rr);
    inet_pton(t==1?AF_INET:AF_INET6,t==1?(allow?"192.0.2.11":"0.0.0.0"):(allow?"2001:db8::11":"::"),buf+off);
    usleep(120000);
    sendto(fd,buf,off+len,0,(void*)&src,size);
    printf("wire %s QTYPE=%d\n",allow?"allow":"block",t);
}
static int raw(const char *ip,int port,const char *domain) {
    unsigned char b[2048]={0x42,0x39,1,0,0,1};
    int off=12,fd=socket(AF_INET,SOCK_DGRAM,0);
    while(*domain) {
        int l=strcspn(domain,".");
        if(l<1 || l>63 || off+1+l>255)return 2;
        b[off++]=l;
        memcpy(b+off,domain,l);off+=l;domain+=l;
        if(*domain)domain++;
    }
    b[off++]=0;b[off++]=0;b[off++]=1;b[off++]=0;b[off++]=1;
    struct sockaddr_in a={.sin_family=AF_INET,.sin_port=htons(port)};
    if (inet_pton(AF_INET,ip,&a.sin_addr)!=1 || connect(fd,(void*)&a,sizeof(a)) || send(fd,b,off,0)!=off){perror("send");return 2;}
    struct pollfd p={fd,POLLIN,0};
    if(poll(&p,1,2200)<=0){puts("timeout");return 1;}
    int n=recv(fd,b,sizeof(b),0);
    if(n<12){perror("recv");return 1;}
    printf("rcode=%d records=%d bytes=%d\n",b[3]&15,b[7],n);
    return 0;
}
// Short-lived experiment only. Restrict forwarding to two exact test names.
static int relay(const char *dns) {
    int in=listener(35433);
    struct sockaddr_in remote={.sin_family=AF_INET,.sin_port=htons(53)};
    if(inet_pton(AF_INET,dns,&remote.sin_addr)!=1)return 1;
    puts("relay ready");
    struct pollfd p={in,POLLIN,0};
    while(poll(&p,1,8000)>0){
        unsigned char b[4096],reply[4096];
        struct sockaddr_in peer;
        socklen_t size=sizeof(peer);
        int n=recvfrom(in,b,sizeof(b),0,(void*)&peer,&size);
        if(n<30 || b[4] || b[5]!=1 || (b[2]&128))continue;
        if(!((!strncasecmp((char*)b+12,"\5sdkfp\2jd\3com",13) && !b[25]) ||
             (n>=33 && !strncasecmp((char*)b+12,"\3www\7example\3org",16) && !b[28])))continue;
        int fd=socket(AF_INET,SOCK_DGRAM,0);
        struct pollfd r={fd,POLLIN,0};
        if(connect(fd,(void*)&remote,sizeof(remote))==0 && send(fd,b,n,0)==n && poll(&r,1,1800)>0){
            int m=recv(fd,reply,sizeof(reply),0);
            if(m>=12 && !memcmp(reply,b,2) && (reply[2]&128)){
                printf("relay rcode=%d records=%d\n",reply[3]&15,reply[7]);
                sendto(in,reply,m,0,(void*)&peer,size);
            }
        }
        close(fd);
    }
    return 0;
}
int main(int argc,char**argv) {
    setbuf(stdout,NULL);
    alarm(40);
    if(argc==3 && !strcmp(argv[1],"relay"))return relay(argv[2]);
    if(argc==4)return raw(argv[1],atoi(argv[2]),argv[3]);
    if(argc==2 && !strcmp(argv[1],"serve")){
        struct pollfd p[2]={{listener(35431),POLLIN,0},{listener(35432),POLLIN,0}};
        puts("ready");
        while(poll(p,2,10000)>0)for(int i=0;i<2;i++)if(p[i].revents&POLLIN)answer(p[i].fd,i==0);
        return 0;
    }
    if(argc!=3)return 2;
    struct addrinfo hints={.ai_family=atoi(argv[2])==6?AF_INET6:AF_INET,.ai_socktype=SOCK_STREAM},*r;
    int status=getaddrinfo(argv[1],NULL,&hints,&r);
    if(status){printf("uid=%d error=%s\n",getuid(),gai_strerror(status));return 1;}
    char ip[128]={0};
    getnameinfo(r->ai_addr,r->ai_addrlen,ip,sizeof(ip),NULL,0,NI_NUMERICHOST);
    printf("uid=%d %s\n",getuid(),ip);
    freeaddrinfo(r);
    return 0;
}
