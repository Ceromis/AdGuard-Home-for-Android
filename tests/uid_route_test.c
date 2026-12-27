// Build with the Android NDK for API 24 and run on an ARM64 device.
// Synthetic UDP rows only. No live DNS requests or firewall changes.
#define main aghuid_entry
#include "../native/aghuid.c"
#undef main
#include <assert.h>
#define ROW4 "  311: 0100007F:CD14 0100007F:0035 01 0:0 00:0 0 "
static unsigned lookup(const char *rows) {
    FILE *f=fmemopen((void *)rows,strlen(rows),"r");
    assert(f);
    struct sockaddr_in client={.sin_family=AF_INET,.sin_port=htons(0xCD14),
        .sin_addr.s_addr=htonl(INADDR_LOOPBACK)};
    unsigned uid=socket_uid(f,&client);
    fclose(f);
    return uid;
}
int main(void) {
    assert(lookup(ROW4 "10123 0 0\n")==10123);
    assert(lookup(ROW4 "1010123 0 0\n")==1010123);
    assert(!lookup(ROW4 "0 0 0\n"));
    assert(!lookup(ROW4 "10123\n" ROW4 "10456\n"));
    assert(!lookup("  1: 0200007F:CD14 0100007F:0035 01 0:0 00:0 0 10123\n"));
    assert(!lookup("  1: 0100007F:CD15 0100007F:0035 01 0:0 00:0 0 10123\n"));
    assert(!lookup("  1: 0100007F:CD14 0100007F:0036 01 0:0 00:0 0 10123\n"));
    assert(!lookup(ROW4 "invalid\n"));
    unsigned char query[17]={0,1,1,0,0,1,0,0,0,0,0,0,0,0,1,0,1};
    unsigned char reply[33]={0,1,129,128,0,1,0,1,0,0,0,0,0,0,1,0,1,
                            192,12,0,1,0,1,0,0,0,5,0,4,1,2,3,4};
    assert(positive_a(reply,33,query,17));
    assert(!positive_a(reply,32,query,17));
    reply[29]=0; assert(!positive_a(reply,33,query,17));
    reply[29]=1; reply[3]=130; assert(!positive_a(reply,33,query,17));
    reply[3]=128; reply[1]=2; assert(!positive_a(reply,33,query,17));
    // AGH-generated NXDOMAIN for aeventlog.beacon.qq.com, A.
    unsigned char denied[]={
        35,44,129,131,0,1,0,0,0,1,0,0,9,97,101,118,
        101,110,116,108,111,103,6,98,101,97,99,111,110,2,113,113,
        3,99,111,109,0,0,1,0,1,192,12,0,6,0,1,0,
        0,0,30,0,69,25,102,97,107,101,45,102,111,114,45,110,
        101,103,97,116,105,118,101,45,99,97,99,104,105,110,103,7,
        97,100,103,117,97,114,100,192,32,10,104,111,115,116,109,97,
        115,116,101,114,192,12,0,1,136,148,0,0,7,8,0,0,
        3,132,0,9,58,128,0,1,81,128
    };
    int end=skip_name(denied,sizeof(denied),12,0)+4;
    unsigned char request[288]={0};
    memcpy(request,denied,end);
    request[2]=1;request[3]=0;request[9]=0;
    assert(simple_query(request,end,end));
    assert(!simple_query(request,end+1,end));
    assert(blocked_lifetime(denied,sizeof(denied),end)==30);
    for(int n=end;n<(int)sizeof(denied);n++)assert(!blocked_lifetime(denied,n,end));
    denied[end+13]^=1;
    assert(!blocked_lifetime(denied,sizeof(denied),end));
    denied[end+13]^=1;
    assert(expire(denied,sizeof(denied),end));
    assert(!blocked_lifetime(denied,sizeof(denied),end));
    struct pending job={.uid=10123,.keylen=end};
    memcpy(job.key,request+2,end-2);
    config_path="/proc/self/exe";
    remember_negative(&job,denied,sizeof(denied),130);
    request[0]=99;
    struct negative *hit=cached_negative(10123,request,end,110);
    assert(hit && hit->reply[0]==99 && !memcmp(hit->reply+2,denied+2,sizeof(denied)-2));
    assert(!cached_negative(10124,request,end,110));
    assert(!cached_negative(10123,request,end,130));
    request[end-3]=28;
    assert(!cached_negative(10123,request,end,110));
    request[end-3]=1;
    jobs[0].keylen=end;
    request_flush(SIGUSR1);
    flush_pending();
    assert(!jobs[0].keylen && !cached_negative(10123,request,end,110));
    remember_negative(&job,denied,sizeof(denied),130);
    config_path="/dev/null";
    assert(!cached_negative(10123,request,end,111));
    puts("UID route and DNS answer checks passed");
}
