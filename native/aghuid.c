// Match the socket UID assigned by Android DNSResolver, not the process owning the file.
#include <linux/bpf.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <sys/syscall.h>
#include <fcntl.h>

#define PTR(p) ((uint64_t)(uintptr_t)(p))
#define INS(op,d,s,o,k) { .code=(op),.dst_reg=(d),.src_reg=(s),.off=(o),.imm=(k) }
static int call(int cmd,union bpf_attr *attr) {
    return syscall(__NR_bpf,cmd,attr,sizeof(*attr));
}
static int pin_uid(int argc,char **argv) {
    if(argc!=3) return 2;
    char *end;
    long uid=strtol(argv[1],&end,10);
    if(*end || uid<10000 || uid>999999999 || uid%100000<10000 || uid%100000>19999) return 2;
    struct bpf_insn code[]={
        INS(BPF_JMP|BPF_CALL,0,0,0,BPF_FUNC_get_socket_uid),
        INS(BPF_ALU64|BPF_MOV|BPF_X,1,0,0,0),
        INS(BPF_ALU64|BPF_MOV|BPF_K,0,0,0,0),
        INS(BPF_JMP|BPF_JNE|BPF_K,1,0,1,uid),
        INS(BPF_ALU64|BPF_MOV|BPF_K,0,0,0,1),
        INS(BPF_JMP|BPF_EXIT,0,0,0,0),
    };
    char log[4096]={0};
    union bpf_attr prog={.prog_type=BPF_PROG_TYPE_SOCKET_FILTER,.insn_cnt=sizeof(code)/sizeof(code[0]),
        .insns=PTR(code),.license=PTR("GPL"),.log_buf=PTR(log),.log_size=sizeof(log),.log_level=1};
    int fd=call(BPF_PROG_LOAD,&prog);
    if(fd<0){perror("socket filter");fprintf(stderr,"%.400s\n",log);return 1;}
    union bpf_attr pin={.pathname=PTR(argv[2]),.bpf_fd=fd};
    if(call(BPF_OBJ_PIN,&pin)<0){perror("pin");return 1;}
    return 0;
}

#include <arpa/inet.h>
#include <poll.h>
#include <string.h>
#include <time.h>
#include <errno.h>

static unsigned word(const unsigned char *b) { return b[0]*256u+b[1]; }
static int skip_name(unsigned char *b,int n,int pos,int compression) {
    while(pos<n) {
        unsigned l=b[pos++];
        if(!l) return pos;
        if(compression && l>=192 && pos<n) return pos+1;
        if(l>63) break;
        pos+=l;
    }
    return -1;
}
// Android caches positive replies per network across UIDs. Do not let an
// allowed reply populate that shared cache. Leave EDNS flags intact.
static int expire(unsigned char *b,int n,int q) {
    unsigned count=word(b+6)+word(b+8)+word(b+10);
    while(count--) {
        int p=skip_name(b,n,q,1);
        if(p<0 || p+10>n) return 0;
        if(word(b+p)!=41) memset(b+p+4,0,4);
        if(word(b+p)==6 && word(b+p+8)>=20 && p+10+word(b+p+8)<=(unsigned)n)
            memset(b+p+10+word(b+p+8)-4,0,4);
        q=p+10+word(b+p+8);
        if(q>n) return 0;
    }
    return q==n;
}
struct pending {
    struct sockaddr_in client;
    uint16_t id;
    unsigned char original[2],question[260];
    int len;
    time_t until;
};
static struct pending jobs[128];
static int relay(const char *ip) {
    int filtered=!strcmp(ip,"127.0.0.1");
    struct sockaddr_in local={.sin_family=AF_INET,.sin_port=htons(filtered?35436:35434),.sin_addr.s_addr=htonl(INADDR_LOOPBACK)};
    struct sockaddr_in remote={.sin_family=AF_INET,.sin_port=htons(filtered?5353:53)};
    if(inet_pton(AF_INET,ip,&remote.sin_addr)!=1 || (!filtered && (ntohl(remote.sin_addr.s_addr)>>24)==127)) return 2;
    int server=socket(AF_INET,SOCK_DGRAM|SOCK_CLOEXEC,0);
    int upstream=socket(AF_INET,SOCK_DGRAM|SOCK_CLOEXEC,0);
    if(bind(server,(void*)&local,sizeof(local))) return 1;
    local.sin_port=0;local.sin_addr.s_addr=INADDR_ANY;
    socklen_t size=sizeof(local);
    if(bind(upstream,(void*)&local,size)||getsockname(upstream,(void*)&local,&size)||connect(upstream,(void*)&remote,sizeof(remote))) return 1;
    printf("%u\n",ntohs(local.sin_port)); fflush(stdout);
    struct pollfd fds[2]={{server,POLLIN,0},{upstream,POLLIN,0}};
    for(;;) {
        if(poll(fds,2,-1)<0) { if(errno==EINTR) continue; return 1; }
        for(int side=1;side>=0;side--) {
            if(!fds[side].revents) continue;
            unsigned char b[4096];
            struct sockaddr_in peer;
            size=sizeof(peer);
            int n=recvfrom(fds[side].fd,b,sizeof(b),MSG_DONTWAIT|MSG_TRUNC,(void*)&peer,&size);
            if(n<17 || n>(int)sizeof(b) || word(b+4)!=1 || (b[2]>>7)!=side || (b[2]&0x78)) continue;
            int p=skip_name(b,n,12,0);
            if(p<0 || p+4>n || p>267 || word(b+p+2)!=1) continue;
            int len=p+4-12;
            struct timespec now;
            clock_gettime(CLOCK_MONOTONIC,&now);
            if(!side) {
                if (!peer.sin_port) continue;
                unsigned i;
                for(i=0;i<128 && jobs[i].until>now.tv_sec;i++) {}
                if(i==128) continue;
                struct pending *job=&jobs[i];
                job->client=peer; job->until=now.tv_sec+4;
                memcpy(job->original,b,2);memcpy(job->question,b+12,len);job->len=len;
                do {
                    job->id=(uint16_t)arc4random();
                    unsigned j=0;
                    for(;j<128;j++) if(j!=i && jobs[j].until>now.tv_sec && jobs[j].id==job->id) break;
                    if(j==128) break;
                } while(1);
                memcpy(b,&job->id,2);
                if(send(upstream,b,n,0)!=n) job->until=0;
            } else {
                for(int i=0;i<128;i++) {
                    struct pending *job=&jobs[i];
                    if(job->until<=now.tv_sec || memcmp(&job->id,b,2) || job->len!=len || memcmp(job->question,b+12,len)) continue;
                    if((!filtered || (b[3]&15)==3) && !expire(b,n,p+4)) break;
                    memcpy(b,job->original,2);
                    sendto(server,b,n,0,(void*)&job->client,sizeof(job->client));job->until=0;break;
                }
            }
        }
    }
}
int main(int argc,char **argv) {
    if(argc==3 && !strcmp(argv[1],"relay")) return relay(argv[2]);
    return pin_uid(argc,argv);
}

