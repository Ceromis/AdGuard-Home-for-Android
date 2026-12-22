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
    puts("UID route and DNS answer checks passed");
}
