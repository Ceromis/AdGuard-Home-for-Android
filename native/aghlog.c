// Bounded diagnostic output. The parent execs the original program, so PID
// ownership checks, signals, and the core's privilege drop remain unchanged.
#define _GNU_SOURCE
#define _FILE_OFFSET_BITS 64
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/file.h>
#include <time.h>
#include <unistd.h>

enum { LIMIT = 512*1024, KEEP = LIMIT/2, RATE = 32*1024 };
static char tail[KEEP];

static int write_all(int fd, const char *p, size_t size) {
    while (size) {
        ssize_t n = write(fd, p, size);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return -1;
        p += n;
        size -= n;
    }
    return 0;
}

static int store(const char *path, const char *data, size_t size) {
    struct stat st;
    int fd = open(path, O_RDWR|O_APPEND|O_CLOEXEC|O_NOFOLLOW|O_NONBLOCK);
    if (fd < 0) return -1;
    int result = -1;
    if (flock(fd, LOCK_EX|LOCK_NB) || fstat(fd, &st) ||
        !S_ISREG(st.st_mode) || st.st_nlink != 1) goto done;
    // Keep the inode: older running cores may still have it open for append.
    if (st.st_size > LIMIT - (off_t)size) {
        if (pread(fd, tail, KEEP, st.st_size-KEEP) != KEEP) goto done;
        if (ftruncate(fd, 0) || write_all(fd, tail, KEEP)) goto done;
    }
    result = write_all(fd, data, size);
done:
    close(fd);
    return result;
}

static void drain(int fd, const char *path) {
    char buf[8192];
    struct timespec now;
    time_t next = 0;
    size_t left = RATE;
    int warned = 0;
    for (;;) {
        ssize_t n = read(fd, buf, sizeof(buf));
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return;
        if (clock_gettime(CLOCK_MONOTONIC, &now)) continue;
        if (now.tv_sec >= next) {
            next = now.tv_sec + 60;
            left = RATE;
            warned = 0;
        }
        size_t take = (size_t)n < left ? (size_t)n : left;
        if (take) {
            left -= take;
            if (store(path, buf, take)) left = 0;
        }
        if ((size_t)n > take && !warned) {
            static const char msg[] = "\n[aghlog] log flood suppressed for this minute\n";
            store(path, msg, sizeof(msg)-1);
            warned = 1;
        }
    }
}

int main(int argc, char **argv) {
    // Bound I/O before counting lines. A single old line may span gigabytes.
    if (argc == 3 && !strcmp(argv[1], "--tail")) {
        int fd = open(argv[2], O_RDONLY|O_NOFOLLOW|O_NONBLOCK|O_CLOEXEC);
        struct stat st;
        if (fd < 0 || fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_nlink != 1) return 1;
        const off_t cap = 24*1024;
        ssize_t n = pread(fd, tail, cap, st.st_size > cap ? st.st_size-cap : 0);
        close(fd);
        if (n <= 0) return 1;
        size_t start = 0;
        if (st.st_size > cap) {
            while (start < (size_t)n && (tail[start] & 0xc0) == 0x80) start++;
        }
        return write_all(1, tail+start, n-start) != 0;
    }
    if (argc >= 3 && !strcmp(argv[1], "--trim")) {
        int failed = 0;
        for (int i=2; i<argc; i++) if (store(argv[i], NULL, 0)) failed = 1;
        return failed;
    }
    if (argc < 3) return 64;
    // Create once. Never recreate removed plugin logs while draining.
    int file = open(argv[1], O_CREAT|O_APPEND|O_NOFOLLOW|O_CLOEXEC|O_WRONLY|O_NONBLOCK, 0600);
    if (file >= 0) close(file);
    int nullfd = open("/dev/null", O_RDWR|O_CLOEXEC);
    if (nullfd < 0 || dup2(nullfd, 1) < 0 || dup2(nullfd, 2) < 0) return 1;
    if (nullfd > 2) close(nullfd);
    int p[2];
    if (!pipe2(p, O_CLOEXEC)) {
        pid_t reader = fork();
        if (reader == 0) {
            close(p[1]);
            close(0); close(1); close(2);
            drain(p[0], argv[1]);
            _exit(0);
        }
        close(p[0]);
        if (reader > 0) {
            if (dup2(p[1], 1) < 0 || dup2(p[1], 2) < 0) return 1;
        }
        close(p[1]);
    }
    execv(argv[2], argv+2);
    return 127;
}
