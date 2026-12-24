// Emergency cap for the two AGH query history files only. No directory walks.
#define _GNU_SOURCE
#define _FILE_OFFSET_BITS 64
#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <unistd.h>

enum { LIMIT = 16 * 1024 * 1024, KEEP = 256 * 1024 };
static char tail[KEEP];

static int trim(int dir, const char *name) {
    struct stat s, current;
    int fd = openat(dir, name, O_RDWR|O_NOFOLLOW|O_CLOEXEC|O_NONBLOCK);
    if (fd < 0) return errno == ENOENT ? 0 : 1;
    int rc = 1;
    if (fstat(fd, &s) || !S_ISREG(s.st_mode) || s.st_nlink != 1) goto done;
    if (s.st_size <= LIMIT) { rc = 0; goto done; }
    if (flock(fd, LOCK_EX|LOCK_NB) ||
        pread(fd, tail, KEEP, s.st_size - KEEP) != KEEP) goto done;
    // Keep only complete newline-delimited records, never a partial JSON prefix.
    size_t first = 0, end = KEEP;
    while (first < end && tail[first++] != '\n') {}
    while (end > first && tail[end-1] != '\n') end--;
    if (fstatat(dir, name, &current, AT_SYMLINK_NOFOLLOW) ||
        s.st_dev != current.st_dev || s.st_ino != current.st_ino ||
        s.st_size != current.st_size || current.st_nlink != 1) goto done;
    // Reclaim space even on a full volume. Do not create a second large copy.
    if (ftruncate(fd, 0)) goto done;
    size_t off = first;
    while (off < end) {
        ssize_t n = write(fd, tail+off, end-off);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) goto done;
        off += n;
    }
    printf("query history %s reduced from %lld to %zu bytes\n", name,
           (long long)s.st_size, end-first);
    rc = 0;
done:
    close(fd);
    return rc;
}

int main(int argc, char **argv) {
    if (argc != 2) return 64;
    int work = open(argv[1], O_RDONLY|O_DIRECTORY|O_NOFOLLOW|O_CLOEXEC);
    if (work < 0) return errno == ENOENT ? 0 : 1;
    int dir = openat(work, "data", O_RDONLY|O_DIRECTORY|O_NOFOLLOW|O_CLOEXEC);
    int missing = errno == ENOENT;
    close(work);
    if (dir < 0) return missing ? 0 : 1;
    int rc = trim(dir, "querylog.json");
    rc |= trim(dir, "querylog.json.1");
    close(dir);
    return rc;
}
