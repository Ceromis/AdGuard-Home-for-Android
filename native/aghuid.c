// Resolve Android DNSResolver socket ownership outside netd's iptables tables.
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <arpa/inet.h>
#include <poll.h>
#include <string.h>
#include <time.h>
#include <errno.h>
#include <signal.h>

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
    int len,route;
    unsigned uid;
    unsigned char key[288];
    int keylen;
    time_t until;
};
static struct pending jobs[128];
// Only inspect live, connected IPv4 DNS sockets. Never infer ownership
// from a port alone, reuse a stale result or allow an ambiguous match.
static unsigned socket_uid(FILE *udp,const struct sockaddr_in *client) {
    unsigned uid=0;
    char line[512],key[32];
    snprintf(key,sizeof(key),"%08X:%04X ",client->sin_addr.s_addr,ntohs(client->sin_port));
    if(fseek(udp,0,SEEK_SET))return 0;
    while(fgets(line,sizeof(line),udp)) {
        char *addr=strchr(line,':');
        if(!addr || strncmp(addr+1," ",1) || strncmp(addr+2,key,14))continue;
        unsigned owner,port;
        if(sscanf(addr+16,"%*x:%x %*s %*s %*s %*s %u",&port,&owner)!=2 ||
           port!=53 || !owner || uid)return 0;
        uid=owner;
    }
    return ferror(udp)?0:uid;
}

// The system resolver cache is shared across UIDs. Keep a small, separate
// negative cache for the filtered route only. Never return a nonzero TTL.
struct negative {
    unsigned uid;
    int keylen, size;
    unsigned char key[288], reply[512];
    time_t until;
    ino_t inode;
    struct timespec modified;
};
static struct negative negatives[64];
static unsigned next_negative;
static volatile sig_atomic_t flush_requested;
static void request_flush(int sig) { (void)sig; flush_requested=1; }
static void flush_pending(void) {
    if(!flush_requested)return;
    flush_requested=0;
    memset(negatives,0,sizeof(negatives));
    for(unsigned i=0;i<128;i++)jobs[i].keylen=0;
}
static const char *config_path="/data/adb/agh/AdGuardHome.yaml";

// Only ordinary A/AAAA requests, optionally with a plain EDNS OPT. Match
// everything except the transaction ID, including question case and flags.
static int simple_query(const unsigned char *b,int n,int end) {
    if(n>288 || (word(b+end-4)!=1 && word(b+end-4)!=28) ||
       word(b+2)!=256 || word(b+6) || word(b+8))return 0;
    if(!word(b+10))return end==n;
    return word(b+10)==1 && end+11==n && !b[end] && word(b+end+1)==41 &&
        !word(b+end+5) && !word(b+end+7) && !word(b+end+9);
}
static struct negative *cached_negative(unsigned uid,const unsigned char *b,int n,time_t now) {
    struct stat st;
    for(unsigned i=0;i<64;i++){
        struct negative *c=&negatives[i];
        if(c->until<=now || c->uid!=uid || c->keylen!=n || memcmp(c->key,b+2,n-2))continue;
        if(stat(config_path,&st) || st.st_ino!=c->inode ||
           st.st_mtim.tv_sec!=c->modified.tv_sec || st.st_mtim.tv_nsec!=c->modified.tv_nsec){
            c->until=0;
            return NULL;
        }
        memcpy(c->reply,b,2);
        return c;
    }
    return NULL;
}
// Identify only AGH's synthetic negative SOA. Do not cache real upstream
// failures, non-existent domains, EDNS options or responses containing IPs.
static unsigned blocked_lifetime(unsigned char *b,int n,int end) {
    static const char marker[]="\031fake-for-negative-caching\007adguard";
    if(n>512 || word(b+2)!=0x8183 || word(b+6) || word(b+8)!=1)return 0;
    int p=skip_name(b,n,end,1);
    if(p<0 || p+10>n || word(b+p)!=6 || word(b+p+2)!=1)return 0;
    int len=word(b+p+8),tail=p+10+len;
    if(tail>n || len<(int)sizeof(marker)+20 || memcmp(b+p+10,marker,sizeof(marker)-1))return 0;
    if(word(b+10) && (word(b+10)!=1 || tail+11!=n || b[tail] ||
       word(b+tail+1)!=41 || word(b+tail+9)))return 0;
    unsigned ttl=(word(b+p+4)<<16)|word(b+p+6);
    unsigned minimum=(word(b+tail-4)<<16)|word(b+tail-2);
    if(minimum<ttl)ttl=minimum;
    return ttl>30?30:ttl;
}
static void remember_negative(struct pending *job,unsigned char *b,int n,time_t until) {
    struct stat st;
    if(stat(config_path,&st))return;
    struct negative *c=&negatives[next_negative++%64];
    c->uid=job->uid;c->until=until;c->keylen=job->keylen;c->size=n;
    c->inode=st.st_ino;c->modified=st.st_mtim;
    memcpy(c->key,job->key,job->keylen-2);
    memcpy(c->reply,b,n);
}

struct rule {unsigned uid; uint64_t hits;};
enum { ROW=39 };
static int relay(const char *ip,const char *path,int count,char **ids) {
    if(count<1 || count>65536)return 2;
    if(signal(SIGUSR1,request_flush)==SIG_ERR)return 1;
    struct rule *rules=calloc(count,sizeof(*rules));
    if(!rules)return 1;
    FILE *udp=fopen("/proc/net/udp","re");
    char header[512];
    if(!udp || !fgets(header,sizeof(header),udp) || !strstr(header,"local_address"))return 1;
    int fd=open(path,O_RDWR|O_CREAT|O_EXCL|O_NOFOLLOW|O_CLOEXEC,0600);
    if(fd<0 || ftruncate(fd,count*ROW))return 1;
    char *stats=mmap(NULL,count*ROW,PROT_READ|PROT_WRITE,MAP_SHARED,fd,0);
    close(fd);
    if(stats==MAP_FAILED)return 1;
    for(int i=0;i<count;i++) {
        char *end;
        long uid=strtol(ids[i],&end,10);
        if(*end || uid<10000 || uid>999999999 || uid%100000<10000 || uid%100000>19999)return 2;
        rules[i].uid=uid;
        char row[ROW+1];
        snprintf(row,sizeof(row),"hits %9ld %23d\n",uid,0);
        memcpy(stats+i*ROW,row,ROW);
    }
    struct sockaddr_in local={.sin_family=AF_INET,.sin_port=htons(35436),.sin_addr.s_addr=htonl(INADDR_LOOPBACK)};
    struct sockaddr_in remote={.sin_family=AF_INET,.sin_port=htons(53)};
    if(inet_pton(AF_INET,ip,&remote.sin_addr)!=1 || (ntohl(remote.sin_addr.s_addr)>>24)==127)return 2;
    int server=socket(AF_INET,SOCK_DGRAM|SOCK_CLOEXEC,0);
    int upstream=socket(AF_INET,SOCK_DGRAM|SOCK_CLOEXEC,0);
    int filter=socket(AF_INET,SOCK_DGRAM|SOCK_CLOEXEC,0);
    if(bind(server,(void*)&local,sizeof(local)))return 1;
    local.sin_port=htons(5353);
    if(connect(filter,(void*)&local,sizeof(local)))return 1;
    socklen_t size=sizeof(local);
    if(connect(upstream,(void*)&remote,sizeof(remote))||getsockname(upstream,(void*)&local,&size))return 1;
    printf("%u\n",ntohs(local.sin_port)); fflush(stdout);
    struct pollfd fds[3]={{server,POLLIN,0},{filter,POLLIN,0},{upstream,POLLIN,0}};
    for(;;) {
        if(poll(fds,3,-1)<0) { if(errno==EINTR) continue; return 1; }
        for(int side=2;side>=0;side--) {
            if(!fds[side].revents) continue;
            unsigned char b[4096];
            struct sockaddr_in peer;
            size=sizeof(peer);
            int n=recvfrom(fds[side].fd,b,sizeof(b),MSG_DONTWAIT|MSG_TRUNC,(void*)&peer,&size);
            if(n<17 || n>(int)sizeof(b) || word(b+4)!=1 || (b[2]>>7)!=(side!=0) || (b[2]&0x78)) continue;
            flush_pending();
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
                unsigned uid=socket_uid(udp,&peer);
                int idx=0;
                while(idx<count && rules[idx].uid!=uid)idx++;
                job->route=idx<count?2:1;
                job->keylen=0;
                if(job->route==1 && uid && simple_query(b,n,p+4)) {
                    struct negative *hit=cached_negative(uid,b,n,now.tv_sec);
                    if(hit) {
                        sendto(server,hit->reply,hit->size,0,(void*)&peer,sizeof(peer));
                        job->until=0;
                        continue;
                    }
                    job->uid=uid;job->keylen=n;
                    memcpy(job->key,b+2,n-2);
                }
                memcpy(b,&job->id,2);
                if(send(fds[job->route].fd,b,n,0)!=n)job->until=0;
                else if(idx<count) {
                    char value[24];
                    snprintf(value,sizeof(value),"%23llu",(unsigned long long)++rules[idx].hits);
                    memcpy(stats+idx*ROW+15,value,23);
                }
            } else {
                for(int i=0;i<128;i++) {
                    struct pending *job=&jobs[i];
                    if(job->route!=side || job->until<=now.tv_sec || memcmp(&job->id,b,2) || job->len!=len || memcmp(job->question,b+12,len)) continue;
                    unsigned ttl=side==1 && job->keylen?blocked_lifetime(b,n,p+4):0;
                    if((side==2 || (b[3]&15)==3) && !expire(b,n,p+4)) break;
                    if(ttl)remember_negative(job,b,n,now.tv_sec+ttl);
                    memcpy(b,job->original,2);
                    sendto(server,b,n,0,(void*)&job->client,sizeof(job->client));job->until=0;break;
                }
            }
        }
    }
}
// Compare Android resolver failures with a direct local A lookup. Never
// contact an external server here or infer success from an open UDP port.
static int positive_a(unsigned char *b,int n,const unsigned char *q,int len) {
    if(n<len || word(b)!=word(q) || (b[2]&0xfa)!=0x80 || (b[3]&15) ||
       word(b+4)!=1 || memcmp(b+12,q+12,len-12))return 0;
    int pos=len;
    for(unsigned j=0;j<word(b+6);j++){
        pos=skip_name(b,n,pos,1);
        if(pos<0 || pos+10>n)return 0;
        int bytes=(int)word(b+pos+8);
        if(pos+10+bytes>n)return 0;
        if(word(b+pos)==1 && word(b+pos+2)==1 && bytes==4 &&
           b[pos+10]!=0 && b[pos+10]!=127 && b[pos+10]<224)return 1;
        pos+=10+bytes;
    }
    return 0;
}

static int probe_local(void) {
    unsigned char q[]={0,0,1,0,0,1,0,0,0,0,0,0,7,'e','x','a','m','p','l','e',3,'c','o','m',0,0,1,0,1};
    unsigned char answer[2048];
    arc4random_buf(q,2);
    struct sockaddr_in dst={.sin_family=AF_INET,.sin_port=htons(5353),.sin_addr.s_addr=htonl(INADDR_LOOPBACK)};
    int fd=socket(AF_INET,SOCK_DGRAM|SOCK_CLOEXEC,0);
    if(fd<0)return 1;
    struct pollfd p={fd,POLLIN,0};
    int ok=0;
    if(!connect(fd,(void*)&dst,sizeof(dst)) && send(fd,q,sizeof(q),0)==sizeof(q) &&
       poll(&p,1,1500)>0 && (p.revents&POLLIN)){
        int n=recv(fd,answer,sizeof(answer),MSG_DONTWAIT);
        ok=positive_a(answer,n,q,sizeof(q));
    }
    close(fd);
    return !ok;
}

int main(int argc,char **argv) {
    if(argc==2 && !strcmp(argv[1],"probe-local"))return probe_local();
    if(argc>=5 && !strcmp(argv[1],"route"))return relay(argv[2],argv[3],argc-4,argv+4);
    return 2;
}
