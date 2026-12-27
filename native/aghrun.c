/*
 * AdGuard Home for Android - Native UID/GID launcher & Unix-socket helper (aghrun)
 *
 * Modes:
 *   1) aghrun <uid> <gid> <program> [args...]
 *      Launches a core binary (mihomo) under fixed UID:GID (e.g. 0:3005 root:net_admin).
 *   2) aghrun --unix-req <sock_path> <METHOD> <PATH> [JSON_BODY]
 *      Sends one HTTP/1.1 request over an AF_UNIX socket (e.g. Mihomo external-controller-unix)
 *      and returns exit code 0 on HTTP 2xx, non-zero otherwise. Zero TCP ports required.
 */

#define _GNU_SOURCE

#include <arpa/inet.h>
#include <poll.h>
#include <errno.h>
#include <grp.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/resource.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <sys/types.h>
#include <sys/un.h>
#include <unistd.h>

static int parse_id(const char *text, unsigned long *out) {
    char *end = NULL;
    unsigned long value;
    if (text == NULL || text[0] == '\0') return -1;
    errno = 0;
    value = strtoul(text, &end, 10);
    if (errno != 0 || end == text || *end != '\0' || value > 4294967294UL) return -1;
    *out = value;
    return 0;
}

/* Probe both transports on loopback, independent of Internet availability.
 * A live controller alone does not imply that Mihomo has bound its DNS port. */
static int dns_ready(const char *port) {
    unsigned long number;
    if (parse_id(port, &number) || number == 0 || number > 65535) return 64;
    struct sockaddr_in addr = {
        .sin_family = AF_INET, .sin_port = htons((uint16_t)number),
        .sin_addr.s_addr = htonl(INADDR_LOOPBACK)
    };
    int udp = socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (udp < 0) return 1;
    int tcp = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    int rc = 1;
    unsigned char query[] = {
        0,0, 1,0, 0,1, 0,0, 0,0, 0,0, 9,'l','o','c','a','l','h','o','s','t',0, 0,1, 0,1
    };
    unsigned char reply[512];
    query[0] = (unsigned char)(getpid() >> 8);
    query[1] = (unsigned char)getpid();
    if (tcp < 0 || connect(udp, (struct sockaddr *)&addr, sizeof(addr)) ||
        (connect(tcp, (struct sockaddr *)&addr, sizeof(addr)) && errno != EINPROGRESS)) goto done;
    struct pollfd event = {.fd = tcp, .events = POLLOUT};
    int error = 0;
    socklen_t size = sizeof(error);
    if (poll(&event, 1, 80) <= 0 || getsockopt(tcp, SOL_SOCKET, SO_ERROR, &error, &size) ||
        error || send(udp, query, sizeof(query), 0) != (ssize_t)sizeof(query)) goto done;
    event.fd = udp;
    event.events = POLLIN;
    if (poll(&event, 1, 80) > 0 &&
        recv(udp, reply, sizeof(reply), MSG_DONTWAIT) >= (ssize_t)sizeof(query) &&
        !memcmp(query, reply, 2) && (reply[2] & 0x80) &&
        !memcmp(query + 12, reply + 12, sizeof(query) - 12)) rc = 0;
done:
    close(udp);
    if (tcp >= 0) close(tcp);
    return rc;
}

static void raise_nofile_limit(void) {
    static const rlim_t targets[] = {1048576, 262144, 65536};
    size_t i;
    for (i = 0; i < sizeof(targets) / sizeof(targets[0]); ++i) {
        struct rlimit rl;
        rl.rlim_cur = targets[i];
        rl.rlim_max = targets[i];
        if (setrlimit(RLIMIT_NOFILE, &rl) == 0) return;
    }
}

static int send_all(int fd, const char *buf, size_t len) {
    while (len > 0) {
        ssize_t n = send(fd, buf, len, MSG_NOSIGNAL);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        buf += n;
        len -= (size_t) n;
    }
    return 0;
}

static int unix_http_request(const char *sock_path, const char *method, const char *path, const char *body) {
    struct sockaddr_un addr;
    struct timeval tv_snd = {.tv_sec = 3, .tv_usec = 0};
    struct timeval tv_rcv = {.tv_sec = 15, .tv_usec = 0};
    const int totals = !strcmp(method, "TOTALS");
    if (totals) { method = "GET"; tv_rcv.tv_sec = 2; }
    char req[4096];
    char resp[4096];
    size_t body_len = body ? strlen(body) : 0;
    int fd, n, http_code = 0;
    ssize_t r;

    if (strlen(sock_path) >= sizeof(addr.sun_path)) return 64;
    fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return 69;

    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &tv_snd, sizeof(tv_snd));
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv_rcv, sizeof(tv_rcv));

    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    memcpy(addr.sun_path, sock_path, strlen(sock_path) + 1);
    if (connect(fd, (struct sockaddr *) &addr, sizeof(addr)) != 0) {
        close(fd);
        return 69;
    }

    if (body_len > 0) {
        n = snprintf(req, sizeof(req),
                     "%s %s HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\nContent-Length: %zu\r\nConnection: close\r\n\r\n",
                     method, path, body_len);
    } else {
        n = snprintf(req, sizeof(req),
                     "%s %s HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n",
                     method, path);
    }
    if (totals) {
        // HTTP/1.0 avoids chunk framing. Never store the connection list.
        n = snprintf(req, sizeof(req), "GET /connections HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n");
    }
    if (n <= 0 || (size_t) n >= sizeof(req) || send_all(fd, req, (size_t) n) != 0 ||
        (body_len > 0 && send_all(fd, body, body_len) != 0)) {
        close(fd);
        return 70;
    }

    if (totals) {
        size_t used = 0;
        while (used < sizeof(resp)-1) {
            r = recv(fd, resp+used, sizeof(resp)-1-used, 0);
            if (r <= 0) break;
            used += (size_t)r;
            resp[used] = 0;
            char *json = strstr(resp, "\r\n\r\n");
            if (!json || !strstr(json, "\"connections\"")) continue;
            close(fd);
            if (sscanf(resp, "HTTP/%*d.%*d %d", &http_code) != 1 || http_code != 200) return 1;
            long long down, up;
            if (sscanf(json+4, "{\"downloadTotal\":%lld,\"uploadTotal\":%lld", &down, &up) != 2 ||
                down < 0 || up < 0) return 1;
            printf("%lld %lld\n", up, down);
            return 0;
        }
        close(fd);
        return 1;
    }
    r = recv(fd, resp, sizeof(resp) - 1, 0);
    close(fd);
    if (r <= 0) return 70;
    resp[r] = '\0';

    if (sscanf(resp, "HTTP/%*d.%*d %d", &http_code) != 1) return 70;
    return (http_code >= 200 && http_code < 300) ? 0 : 1;
}

int main(int argc, char **argv) {
    unsigned long uid_val = 0;
    unsigned long gid_val = 0;
    gid_t groups[2];
    size_t ngroups = 1;

    if (argc == 3 && !strcmp(argv[1], "--dns-ready"))
        return dns_ready(argv[2]);
    if (argc == 3 && !strcmp(argv[1], "--totals"))
        return unix_http_request(argv[2], "TOTALS", "/connections", NULL);
    if (argc >= 5 && strcmp(argv[1], "--unix-req") == 0) {
        return unix_http_request(argv[2], argv[3], argv[4], argc >= 6 ? argv[5] : NULL);
    }

    if (argc < 4) {
        fprintf(stderr, "usage: aghrun <uid> <gid> <program> [args...]\n");
        return 64;
    }
    if (parse_id(argv[1], &uid_val) != 0 || parse_id(argv[2], &gid_val) != 0) {
        fprintf(stderr, "aghrun: invalid uid or gid\n");
        return 64;
    }

    raise_nofile_limit();

    groups[0] = (gid_t) gid_val;
    if (gid_val != 3003UL) {
        groups[1] = (gid_t) 3003; /* AID_INET */
        ngroups = 2;
    }
    (void) setgroups(ngroups, groups);

    if (setresgid((gid_t) gid_val, (gid_t) gid_val, (gid_t) gid_val) != 0) {
        perror("setresgid");
        return 71;
    }
    if (setresuid((uid_t) uid_val, (uid_t) uid_val, (uid_t) uid_val) != 0) {
        perror("setresuid");
        return 71;
    }

    execv(argv[3], &argv[3]);
    perror("execv");
    return 127;
}
