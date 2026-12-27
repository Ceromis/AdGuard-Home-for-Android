/*
 * ==============================================================================
 * AdGuard Home for Android - 原生控制桥 (aghbridge)
 * ==============================================================================
 *
 * 功能：作为本地控制桥，监听 127.0.0.1:3001 端口，接受来自管理器 App 的控制命令
 *
 * 设计目标：
 *   1. 安全性：仅监听回环地址，不暴露到网络
 *   2. 认证：使用 token 验证请求合法性
 *   3. 权限控制：白名单机制限制可执行的操作
 *   4. 并发处理：fork 子进程处理每个请求
 *
 * 通信协议：AGHCTL/1
 *   请求格式：<protocol> <token> <action> [argument]
 *   响应格式：<protocol> <exit_code>\n<output>
 *
 * 编译方式：
 *   aarch64-linux-android24-clang -Oz -fPIE -pie -fstack-protector-strong \
 *     -D_FORTIFY_SOURCE=2 -Wall -Wextra -Werror -s -o aghbridge aghbridge.c
 *
 * ==============================================================================
 */

#define _GNU_SOURCE

#include <arpa/inet.h>
#include <ctype.h>
#include <errno.h>
#include <dirent.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <strings.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>
#include <time.h>

/* ==============================================================================
 * 常量定义
 * ============================================================================== */

#define BRIDGE_PORT 3001        /* 监听端口（仅回环地址） */
#define MAX_REQUEST 65536       /* 最大请求长度（支持内置代理配置/分应用列表） */
#define MAX_ARGUMENT 60000      /* 最大参数长度 */
#define MAX_OUTPUT 65536        /* 最大命令输出长度（64KB） */
#define MAX_UNIX_RESPONSE (4 * 1024 * 1024) /* Mihomo Unix Socket API 最大响应（4MB） */

/* 通信协议标识 */
static const char *protocol = "AGHCTL/1";

/* 认证 token 由构建脚本通过 -DBRIDGE_TOKEN="..." 注入；
 * 不再使用硬编码常量，防止源码泄漏导致任意 App 在设备上获得 root 级动作。 */
#ifndef BRIDGE_TOKEN
#error "BRIDGE_TOKEN must be defined at compile time (see build.ps1)"
#endif
static const char *token = BRIDGE_TOKEN;

/* ==============================================================================
 * 网络通信辅助函数
 * ============================================================================== */

/*
 * send_all - 可靠地发送全部数据
 *
 * 参数：
 *   fd     - 目标文件描述符
 *   buffer - 发送缓冲区
 *   length - 发送长度
 *
 * 返回：0 = 成功，-1 = 失败
 *
 * 说明：处理部分发送和 EINTR 中断的情况
 */
static int send_all(int fd, const char *buffer, size_t length) {
    while (length > 0) {
        ssize_t sent = send(fd, buffer, length, MSG_NOSIGNAL);
        if (sent < 0) {
            if (errno == EINTR) continue;                      /* 被信号中断，重试 */
            return -1;
        }
        buffer += sent;
        length -= (size_t) sent;
    }
    return 0;
}

/*
 * send_error - 发送错误响应
 *
 * 参数：
 *   fd      - 客户端文件描述符
 *   code    - 错误码
 *   message - 错误信息
 */
static void send_error(int fd, int code, const char *message) {
    char response[384];
    int length = snprintf(response, sizeof(response), "%s %d\n%s\n", protocol, code, message);
    if (length > 0) send_all(fd, response, (size_t) length);
}

/* ==============================================================================
 * 操作白名单验证
 * ============================================================================== */

/*
 * valid_action - 验证操作是否在白名单中
 *
 * 参数：action - 操作名称
 * 返回：1 = 有效，0 = 无效
 *
 * 支持的操作：
 *   - 服务控制：start, stop, restart, status, rules, recover
 *   - 过滤器：filter-seed
 *   - 代理兼容：proxy-enable, proxy-disable, proxy-status, proxy-sync,
 *                proxy-paths, proxy-path-add, proxy-path-delete,
 *                proxy-subscription, proxy-subscription-set,
 *                proxy-subscription-apply, proxy-subscription-delete
 *   - 日志管理：logs-clean, logs-export
 *   - 管理端口：port-set, port-get
 */
static int valid_action(const char *action) {
    static const char *actions[] = {
        "dns-flush", "apps-get", "apps-profiles", "apps-add", "apps-remove",
        "start", "stop", "restart", "status", "rules", "recover", "filter-seed",
        "proxy-enable", "proxy-disable", "proxy-status", "proxy-sync",
        "proxy-paths", "proxy-path-add", "proxy-path-delete",
        "proxy-subscription", "proxy-subscription-set", "proxy-subscription-apply",
        "proxy-subscription-delete", "supervisor-start", "diagnose", "logs-clean", "logs-export", "port-set", "port-get",
        "module-version", "plugin-version", "plugin-status", "plugin-install", "plugin-remove", "box-start", "box-stop", "box-restart", "box-reload", "box-status", "box-history",
        "box-config-get", "box-config-set", "box-subs-get", "box-subs-set", "box-sub-update",
        "box-apps-get", "box-apps-set", "box-rules-get", "box-rules-set",
        "box-logs", "box-check", "box-reset-config", "box-api"
    };
    size_t i;
    for (i = 0; i < sizeof(actions) / sizeof(actions[0]); ++i) {
        if (strcmp(action, actions[i]) == 0) return 1;
    }
    return 0;
}

/*
 * argument_contains_unsafe_char - 检查参数里是否含有 shell 元字符或控制字符。
 * 用于 proxy-path-* 与 proxy-subscription-* 的参数，避免下游 aghctl / proxy-config-editor
 * 收到未净化输入时被解释为 shell 命令或路径穿越。
 */
static int argument_contains_unsafe_char(const char *argument) {
    unsigned char ch;
    for (; *argument != '\0'; ++argument) {
        ch = (unsigned char) *argument;
        /* 禁止：空白、控制字符、shell 元字符 */
        if (ch <= 0x20 || ch == 0x7F) return 1;
        if (ch == '\'' || ch == '"' || ch == '\\' || ch == '`' ||
            ch == '$'  || ch == ';'  || ch == '&'  || ch == '|' ||
            ch == '<'  || ch == '>'  || ch == '('  || ch == ')' ||
            ch == '{'  || ch == '}'  || ch == '['  || ch == ']' ||
            ch == '!'  || ch == '#'  || ch == '~'  || ch == '*' ||
            ch == '?'  || ch == '\n' || ch == '\r') return 1;
    }
    return 0;
}

/*
 * argument_is_safe_path - 验证文件路径参数。仅允许 /data/... 下的绝对路径，
 * 防止普通应用通过 path-add 把模块目录外的文件加入代理配置。
 */
static int argument_is_safe_path(const char *argument) {
    if (argument[0] != '/') return 0;
    /* 禁止父目录引用 */
    if (strstr(argument, "/../") != NULL || strstr(argument, "../") == argument + 1) return 0;
    /* 仅允许 /data/ 下的常见前缀 */
    if (strncmp(argument, "/data/", 6) != 0) return 0;
    return 1;
}

/*
 * argument_is_safe_url - 验证原始订阅 URL。
 * 允许 http/https 以及 URL 常见字符(? & = # ! ~ * + , : @ % / [ ]),
 * 仍拒绝空白、控制字符和可能被下游 shell 误解释的元字符。
 */
static int argument_is_safe_url(const char *argument) {
    unsigned char ch;
    if (strncmp(argument, "https://", 8) != 0 && strncmp(argument, "http://", 7) != 0) return 0;
    for (; *argument != '\0'; ++argument) {
        ch = (unsigned char) *argument;
        if (ch <= 0x20 || ch == 0x7F) return 0;
        if (ch == '\\' || ch == '\'' || ch == '"' || ch == '`' ||
            ch == '$' || ch == ';' || ch == '|' || ch == '<' || ch == '>' ||
            ch == '{' || ch == '}' || ch == '^') return 0;
    }
    return 1;
}

/*
 * argument_is_safe_subscription - 兼容管理器 App 的订阅参数格式。
 * App 会把多行订阅 URL 做 Base64(NO_WRAP) 编码后传入,旧版调用方可能直接传
 * 原始 http(s) URL。两种都必须接受,否则添加订阅会 100% 报
 * "control bridge rejected unsafe argument"。
 */
static int argument_is_safe_subscription(const char *argument) {
    unsigned char ch;
    size_t length = 0;
    if (strncmp(argument, "http://", 7) == 0 || strncmp(argument, "https://", 8) == 0) {
        return argument_is_safe_url(argument);
    }
    while ((ch = (unsigned char) *argument++) != '\0') {
        length++;
        if (length > 8000) return 0;
        if (ch >= 'A' && ch <= 'Z') continue;
        if (ch >= 'a' && ch <= 'z') continue;
        if (ch >= '0' && ch <= '9') continue;
        if (ch == '+' || ch == '/' || ch == '=') continue;
        return 0;
    }
    return length >= 8;
}

/*
 * argument_is_safe_port - 验证管理端口参数。仅接受纯数字且位于 1-65535。
 */
static int argument_is_safe_port(const char *argument) {
    unsigned char ch;
    long value = 0;
    if (argument[0] == '\0') return 0;
    for (; *argument != '\0'; ++argument) {
        ch = (unsigned char) *argument;
        if (ch < '0' || ch > '9') return 0;
        value = value * 10 + (ch - '0');
        if (value > 65535) return 0;
    }
    return value >= 1;
}

static int argument_is_base64(const char *argument) {
    unsigned char ch;
    size_t length = 0;
    while ((ch = (unsigned char) *argument++) != '\0') {
        length++;
        if (length > MAX_ARGUMENT) return 0;
        if (ch >= 'A' && ch <= 'Z') continue;
        if (ch >= 'a' && ch <= 'z') continue;
        if (ch >= '0' && ch <= '9') continue;
        if (ch == '+' || ch == '/' || ch == '=' || ch == '-' || ch == '_') continue;
        return 0;
    }
    return length >= 1;
}

/*
 * valid_argument - 验证需要参数的操作其参数是否合法。
 * 返回 1 表示合法，0 表示应当拒绝。
 */
static int valid_argument(const char *action, const char *argument) {
    if (argument == NULL || argument[0] == '\0') return 0;
    if (strcmp(action, "proxy-subscription-set") == 0 ||
        strcmp(action, "proxy-subscription-apply") == 0) {
        return argument_is_safe_subscription(argument);
    }
    if (strcmp(action, "box-sub-update") == 0)
        return strlen(argument) <= 5 && strspn(argument, "0123456789") == strlen(argument);
    if (strcmp(action, "box-config-set") == 0 ||
        strcmp(action, "box-subs-set") == 0 ||
        strcmp(action, "box-apps-set") == 0 ||
        strcmp(action, "box-rules-set") == 0 ||
        strcmp(action, "box-api") == 0) {
        return argument_is_base64(argument);
    }
    if (strcmp(action, "apps-add") == 0 || strcmp(action, "apps-remove") == 0) {
        size_t n = strspn(argument, "0123456789");
        if (!n || n > 10 || argument[n] != ':') return 0;
        const char *pkg = argument + n + 1;
        size_t len = strlen(pkg);
        return len && len <= 255 && strspn(pkg, "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_.") == len;
    }
    if (argument_contains_unsafe_char(argument)) return 0;
    if (strcmp(action, "proxy-path-add") == 0 || strcmp(action, "proxy-path-delete") == 0) {
        return argument_is_safe_path(argument);
    }
    if (strcmp(action, "port-set") == 0) {
        return argument_is_safe_port(argument);
    }
    return 1;
}

/* ==============================================================================
 * 请求读取
 * ============================================================================== */

/*
 * read_request - 从客户端读取一行请求
 *
 * 参数：
 *   fd     - 客户端文件描述符
 *   buffer - 接收缓冲区
 *   size   - 缓冲区大小
 *
 * 返回：0 = 成功，-1 = 失败
 *
 * 说明：读取到换行符或缓冲区满为止，忽略 \r 字符
 */
static int read_request(int fd, char *buffer, size_t size) {
    size_t used = 0;
    while (used + 1 < size) {
        char value;
        ssize_t count = recv(fd, &value, 1, 0);
        if (count == 0) break;                                 /* 连接关闭 */
        if (count < 0) {
            if (errno == EINTR) continue;                      /* 被信号中断，重试 */
            return -1;
        }
        if (value == '\n') break;                              /* 行结束 */
        if (value == '\r') continue;                           /* 忽略回车 */
        buffer[used++] = value;
    }
    buffer[used] = '\0';
    return used > 0 ? 0 : -1;
}

/* ==============================================================================
 * 命令执行
 * ============================================================================== */

/*
 * run_action - 执行控制命令并返回结果
 *
 * 参数：
 *   fd       - 客户端文件描述符
 *   action   - 要执行的操作
 *   argument - 操作参数（可选）
 *
 * 流程：
 *   1. 创建管道用于捕获子进程输出
 *   2. fork 子进程执行 aghctl 命令
 *   3. 从管道读取子进程输出
 *   4. 等待子进程结束并获取退出码
 *   5. 将结果发送给客户端
 */
static void run_action(int fd, const char *action, const char *argument) {
    const char *ctl = getenv("AGH_CTL");
    int output_pipe[2];
    pid_t pid;
    char output[MAX_OUTPUT + 1];
    size_t used = 0;
    int status = 0;
    int exit_code;

    /* 获取 aghctl 路径 */
    if (ctl == NULL || ctl[0] == '\0') {
        ctl = "/data/adb/modules/adguardhome/system/bin/aghctl";
    }

    /* 创建管道 */
    if (pipe(output_pipe) != 0) {
        send_error(fd, 70, "control bridge could not create a process pipe");
        return;
    }

    /* fork 子进程 */
    pid = fork();
    if (pid < 0) {
        close(output_pipe[0]);
        close(output_pipe[1]);
        send_error(fd, 70, "control bridge could not create a worker process");
        return;
    }

    if (pid == 0) {
        /* === 子进程 === */
        dup2(output_pipe[1], STDOUT_FILENO);                   /* 重定向 stdout */
        /* stderr 不进入协议通道,避免脚本告警污染 App 解析到的输出 */
        int devnull = open("/dev/null", O_WRONLY);
        if (devnull >= 0) {
            dup2(devnull, STDERR_FILENO);
            close(devnull);
        }
        close(output_pipe[0]);                                 /* 关闭读端 */
        close(output_pipe[1]);                                 /* 关闭写端（已 dup） */

        /* 执行 aghctl 命令 */
        if (argument != NULL && argument[0] != '\0') {
            execl("/system/bin/sh", "sh", ctl, action, argument, (char *) NULL);
        } else {
            execl("/system/bin/sh", "sh", ctl, action, (char *) NULL);
        }
        _exit(127);                                            /* exec 失败 */
    }

    /* === 父进程 === */
    close(output_pipe[1]);                                     /* 关闭写端 */

    /* 从管道读取子进程输出 */
    for (;;) {
        char chunk[512];
        ssize_t count = read(output_pipe[0], chunk, sizeof(chunk));
        if (count == 0) break;                                 /* 管道关闭 */
        if (count < 0) {
            if (errno == EINTR) continue;                      /* 被信号中断，重试 */
            break;
        }
        /* 将数据追加到输出缓冲区（限制大小） */
        if (used < MAX_OUTPUT) {
            size_t available = MAX_OUTPUT - used;
            size_t copy = (size_t) count < available ? (size_t) count : available;
            memcpy(output + used, chunk, copy);
            used += copy;
        }
    }
    close(output_pipe[0]);

    /* 等待子进程结束 */
    pid_t waited;
    do {
        waited = waitpid(pid, &status, 0);
    } while (waited < 0 && errno == EINTR);

    /* 获取退出码 */
    if (waited != pid) exit_code = 70;                         /* waitpid 失败 */
    else if (WIFEXITED(status)) exit_code = WEXITSTATUS(status);  /* 正常退出 */
    else if (WIFSIGNALED(status)) exit_code = 128 + WTERMSIG(status);  /* 被信号终止 */
    else exit_code = 70;                                       /* 其他情况 */

    /* 发送响应给客户端 */
    output[used] = '\0';
    char header[48];
    int header_length = snprintf(header, sizeof(header), "%s %d\n", protocol, exit_code);
    if (header_length > 0 && send_all(fd, header, (size_t) header_length) == 0 && used > 0) {
        send_all(fd, output, used);
    }
}

/* ==============================================================================
 * 客户端连接处理
 * ============================================================================== */

/*
 * handle_client - 处理单个客户端连接
 *
 * 参数：fd - 客户端文件描述符
 *
 * 流程：
 *   1. 设置接收和发送超时
 *   2. 设置总超时（60秒）
 *   3. 读取请求
 *   4. 解析协议、token、操作和参数
 *   5. 验证认证信息
 *   6. 验证操作是否在白名单中
 *   7. 执行操作并返回结果
 *
 * 请求格式：
 *   AGHCTL/1 <token> <action> [argument]\n
 *
 * 示例：
 *   AGHCTL/1 79d87c95... start\n
 *   AGHCTL/1 79d87c95... proxy-path-add /path/to/config\n
 */
static int base64_val(unsigned char c) {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '+' || c == '-') return 62;
    if (c == '/' || c == '_') return 63;
    if (c == '=') return -2;
    return -1;
}

static ssize_t decode_base64_buf(const char *src, char *dst, size_t dst_cap) {
    int vals[4];
    int count = 0;
    size_t out_len = 0;
    for (; *src != '\0'; ++src) {
        int v = base64_val((unsigned char) *src);
        if (v == -1) return -1;
        vals[count++] = v;
        if (count == 4) {
            if (vals[0] < 0 || vals[1] < 0) return -1;
            if (out_len + 3 >= dst_cap) return -1;
            dst[out_len++] = (char) ((vals[0] << 2) | (vals[1] >> 4));
            if (vals[2] >= 0) {
                dst[out_len++] = (char) (((vals[1] & 0x0F) << 4) | (vals[2] >> 2));
                if (vals[3] >= 0) {
                    dst[out_len++] = (char) (((vals[2] & 0x03) << 6) | vals[3]);
                }
            }
            count = 0;
        }
    }
    if (count == 2) {
        if (vals[0] < 0 || vals[1] < 0 || out_len + 1 >= dst_cap) return -1;
        dst[out_len++] = (char) ((vals[0] << 2) | (vals[1] >> 4));
    } else if (count == 3) {
        if (vals[0] < 0 || vals[1] < 0 || vals[2] < 0 || out_len + 2 >= dst_cap) return -1;
        dst[out_len++] = (char) ((vals[0] << 2) | (vals[1] >> 4));
        dst[out_len++] = (char) (((vals[1] & 0x0F) << 4) | (vals[2] >> 2));
    } else if (count == 1) {
        return -1;
    }
    dst[out_len] = '\0';
    return (ssize_t) out_len;
}

static int headers_have_chunked(const char *headers, size_t len) {
    const char *p = headers;
    const char *end = headers + len;
    while (p < end) {
        const char *nl = memchr(p, '\n', (size_t) (end - p));
        size_t line_len = nl ? (size_t) (nl - p) : (size_t) (end - p);
        if (line_len >= 18 && strncasecmp(p, "transfer-encoding:", 18) == 0) {
            size_t i;
            for (i = 18; i + 7 <= line_len; ++i) {
                if (strncasecmp(p + i, "chunked", 7) == 0) return 1;
            }
        }
        if (!nl) break;
        p = nl + 1;
    }
    return 0;
}

static size_t decode_chunked_inplace(char *buf, size_t len) {
    size_t r = 0, w = 0;
    while (r < len) {
        size_t chunk_size = 0;
        int has_digit = 0;
        while (r < len && (buf[r] == '\r' || buf[r] == '\n')) r++;
        if (r >= len) break;
        while (r < len && buf[r] != '\r' && buf[r] != '\n' && buf[r] != ';') {
            unsigned char c = (unsigned char) buf[r++];
            unsigned int d;
            if (c >= '0' && c <= '9') d = (unsigned int) (c - '0');
            else if (c >= 'a' && c <= 'f') d = (unsigned int) (c - 'a' + 10);
            else if (c >= 'A' && c <= 'F') d = (unsigned int) (c - 'A' + 10);
            else if (c == ' ' || c == '\t') continue;
            else return w;
            chunk_size = (chunk_size << 4) | d;
            has_digit = 1;
        }
        while (r < len && buf[r] != '\n') r++;
        if (r < len && buf[r] == '\n') r++;
        if (!has_digit || chunk_size == 0) break;
        if (r + chunk_size > len) chunk_size = len - r;
        memmove(buf + w, buf + r, chunk_size);
        w += chunk_size;
        r += chunk_size;
        if (r < len && buf[r] == '\r') r++;
        if (r < len && buf[r] == '\n') r++;
    }
    return w;
}

static void run_box_api(int fd, const char *argument) {
    static char decoded[45056];
    const char *sock_path = getenv("AGH_MIHOMO_SOCK");
    const char *method;
    const char *path;
    const char *body = "";
    char *nl1, *nl2;
    size_t body_len = 0;
    int is_stream = 0;
    int sfd;
    struct sockaddr_un addr;
    struct timeval tv_snd = {.tv_sec = 5, .tv_usec = 0};
    struct timeval tv_rcv = {.tv_sec = 20, .tv_usec = 0};
    char req_hdr[3072];
    int hdr_len;
    char *resp = NULL;
    size_t resp_cap = 16384;
    size_t resp_len = 0;
    const char *hdr_end = NULL;
    size_t hdr_bytes = 0;
    int http_code = 0;
    int chunked = 0;
    char *body_buf = NULL;
    size_t out_len = 0;
    char out_header[64];
    int out_hlen;
    ssize_t dec_len;
    size_t i;

    if (sock_path == NULL || sock_path[0] == '\0') {
        sock_path = "/data/adb/agh/proxy/run/mihomo.sock";
    }
    dec_len = decode_base64_buf(argument, decoded, sizeof(decoded));
    if (dec_len <= 0) {
        send_error(fd, 64, "invalid box-api payload");
        return;
    }
    method = decoded;
    nl1 = strchr(decoded, '\n');
    if (nl1 == NULL) {
        send_error(fd, 64, "invalid box-api format");
        return;
    }
    *nl1 = '\0';
    path = nl1 + 1;
    nl2 = strchr(path, '\n');
    if (nl2 != NULL) {
        *nl2 = '\0';
        body = nl2 + 1;
        body_len = (size_t) ((decoded + dec_len) - body);
    }

    if (strcmp(method, "GET") != 0 && strcmp(method, "PUT") != 0 &&
        strcmp(method, "POST") != 0 && strcmp(method, "PATCH") != 0 &&
        strcmp(method, "DELETE") != 0) {
        send_error(fd, 64, "unsupported box-api method");
        return;
    }
    if (path[0] != '/' || strlen(path) > 2048) {
        send_error(fd, 64, "invalid box-api path");
        return;
    }
    for (i = 0; path[i] != '\0'; ++i) {
        unsigned char c = (unsigned char) path[i];
        if (c <= 0x20 || c == 0x7F) {
            send_error(fd, 64, "invalid box-api path");
            return;
        }
    }

    if (strcmp(path, "/traffic") == 0 || strcmp(path, "/memory") == 0) {
        is_stream = 1;
        tv_rcv.tv_sec = 3;
    } else if (strstr(path, "/providers/") != NULL || strstr(path, "/delay") != NULL) {
        tv_rcv.tv_sec = 35;
    }

    if (strlen(sock_path) >= sizeof(addr.sun_path)) {
        send_error(fd, 70, "invalid unix socket path");
        return;
    }
    sfd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (sfd < 0) {
        send_error(fd, 69, "mihomo-socket-unavailable");
        return;
    }
    setsockopt(sfd, SOL_SOCKET, SO_SNDTIMEO, &tv_snd, sizeof(tv_snd));
    setsockopt(sfd, SOL_SOCKET, SO_RCVTIMEO, &tv_rcv, sizeof(tv_rcv));

    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    memcpy(addr.sun_path, sock_path, strlen(sock_path) + 1);
    if (connect(sfd, (struct sockaddr *) &addr, sizeof(addr)) != 0) {
        close(sfd);
        send_error(fd, 69, "mihomo-socket-unavailable");
        return;
    }

    if (body_len > 0) {
        hdr_len = snprintf(req_hdr, sizeof(req_hdr),
                           "%s %s HTTP/1.1\r\nHost: localhost\r\nAccept: application/json\r\nContent-Type: application/json\r\nContent-Length: %zu\r\nConnection: close\r\n\r\n",
                           method, path, body_len);
    } else {
        hdr_len = snprintf(req_hdr, sizeof(req_hdr),
                           "%s %s HTTP/1.1\r\nHost: localhost\r\nAccept: application/json\r\nConnection: close\r\n\r\n",
                           method, path);
    }
    if (hdr_len <= 0 || (size_t) hdr_len >= sizeof(req_hdr) ||
        send_all(sfd, req_hdr, (size_t) hdr_len) != 0 ||
        (body_len > 0 && send_all(sfd, body, body_len) != 0)) {
        close(sfd);
        send_error(fd, 70, "mihomo-socket-write-failed");
        return;
    }

    resp = (char *) malloc(resp_cap);
    if (resp == NULL) {
        close(sfd);
        send_error(fd, 70, "out of memory");
        return;
    }

    for (;;) {
        char chunk[4096];
        ssize_t n = recv(sfd, chunk, sizeof(chunk), 0);
        if (n == 0) break;
        if (n < 0) {
            if (errno == EINTR) continue;
            break;
        }
        if (resp_len + (size_t) n + 1 > resp_cap) {
            size_t next_cap = resp_cap * 2;
            char *grown;
            while (next_cap < resp_len + (size_t) n + 1) next_cap *= 2;
            if (next_cap > MAX_UNIX_RESPONSE + 8192) next_cap = MAX_UNIX_RESPONSE + 8192;
            if (resp_len + (size_t) n + 1 > next_cap) break;
            grown = (char *) realloc(resp, next_cap);
            if (grown == NULL) break;
            resp = grown;
            resp_cap = next_cap;
        }
        memcpy(resp + resp_len, chunk, (size_t) n);
        resp_len += (size_t) n;
        resp[resp_len] = '\0';

        if (hdr_end == NULL) {
            char *sep = strstr(resp, "\r\n\r\n");
            if (sep != NULL) {
                hdr_end = sep + 4;
                hdr_bytes = (size_t) (hdr_end - resp);
                chunked = headers_have_chunked(resp, hdr_bytes);
            }
        }
        if (is_stream && hdr_end != NULL) {
            /* 流式接口 (/traffic, /memory) 读到第一条完整 JSON 对象即立即返回。 */
            const char *b = resp + hdr_bytes;
            const char *open_brace = strchr(b, '{');
            if (open_brace != NULL && strchr(open_brace, '}') != NULL) {
                break;
            }
        }
    }
    close(sfd);

    if (hdr_end == NULL || sscanf(resp, "HTTP/%*d.%*d %d", &http_code) != 1) {
        free(resp);
        send_error(fd, 70, "mihomo-invalid-http-response");
        return;
    }

    body_buf = resp + hdr_bytes;
    out_len = resp_len - hdr_bytes;
    if (chunked && out_len > 0) {
        out_len = decode_chunked_inplace(body_buf, out_len);
    }
    if (is_stream && out_len > 0) {
        char *start = memchr(body_buf, '{', out_len);
        if (start != NULL) {
            size_t rem = out_len - (size_t) (start - body_buf);
            char *end = memchr(start, '}', rem);
            if (end != NULL) {
                body_buf = start;
                out_len = (size_t) (end - start + 1);
            }
        }
    }

    out_hlen = snprintf(out_header, sizeof(out_header), "%s 0\n%d\n", protocol, http_code);
    if (out_hlen > 0 && send_all(fd, out_header, (size_t) out_hlen) == 0 && out_len > 0) {
        send_all(fd, body_buf, out_len);
    }
    free(resp);
}

static int action_requires_argument(const char *action) {
    return strcmp(action, "proxy-path-add") == 0 || strcmp(action, "proxy-path-delete") == 0 ||
           strcmp(action, "proxy-subscription-set") == 0 ||
           strcmp(action, "proxy-subscription-apply") == 0 ||
           strcmp(action, "apps-add") == 0 || strcmp(action, "apps-remove") == 0 ||
           strcmp(action, "port-set") == 0 ||
           strcmp(action, "box-sub-update") == 0 ||
           strcmp(action, "box-config-set") == 0 || strcmp(action, "box-subs-set") == 0 ||
           strcmp(action, "box-apps-set") == 0 || strcmp(action, "box-rules-set") == 0 ||
           strcmp(action, "box-api") == 0;
}

static size_t next_token(const char **cursor, char *out, size_t capacity) {
    const char *p = *cursor;
    size_t len = 0;
    while (*p == ' ' || *p == '\t') p++;
    if (*p == '\0') {
        out[0] = '\0';
        *cursor = p;
        return 0;
    }
    while (*p != '\0' && *p != ' ' && *p != '\t') {
        if (len + 1 < capacity) out[len++] = *p;
        else return (size_t) -1;
        p++;
    }
    out[len] = '\0';
    *cursor = p;
    return len;
}

static void handle_client(int fd) {
    struct timeval receive_timeout = {.tv_sec = 5, .tv_usec = 0};    /* 接收超时 5 秒 */
    struct timeval send_timeout = {.tv_sec = 10, .tv_usec = 0};     /* 发送超时 10 秒 */
    static char request[MAX_REQUEST];
    static char argument[MAX_ARGUMENT + 1];
    char request_protocol[16];
    char request_token[65];
    char action[32];
    const char *cursor;
    size_t n1, n2, n3, n4;
    int has_arg = 0;

    /* 设置 socket 超时 */
    setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &receive_timeout, sizeof(receive_timeout));
    setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, &send_timeout, sizeof(send_timeout));
    alarm(180);                                                /* 总超时 180 秒(重启等长动作) */

    /* 读取请求 */
    if (read_request(fd, request, sizeof(request)) != 0) {
        send_error(fd, 64, "invalid control request");
        return;
    }

    // Supervisor liveness only. No token, arguments or command dispatch.
    if (strcmp(request, "AGH-PING") == 0) {
        char pong[48];
        int len = snprintf(pong, sizeof(pong), "AGH-PONG %d\n", (int)getppid());
        send_all(fd, pong, (size_t)len);
        return;
    }

    /* 解析请求字段：协议、令牌、操作、可选参数。严格 3 或 4 个字段，拒绝多余尾部字段。 */
    cursor = request;
    n1 = next_token(&cursor, request_protocol, sizeof(request_protocol));
    n2 = next_token(&cursor, request_token, sizeof(request_token));
    n3 = next_token(&cursor, action, sizeof(action));
    if (n1 == 0 || n1 == (size_t) -1 || n2 == 0 || n2 == (size_t) -1 || n3 == 0 || n3 == (size_t) -1) {
        send_error(fd, 77, "control bridge authentication failed");
        return;
    }
    n4 = next_token(&cursor, argument, sizeof(argument));
    if (n4 == (size_t) -1) {
        send_error(fd, 64, "control action argument too large");
        return;
    }
    if (n4 > 0) {
        has_arg = 1;
        while (*cursor == ' ' || *cursor == '\t') cursor++;
        if (*cursor != '\0') {
            send_error(fd, 64, "invalid control action argument");
            return;
        }
    }

    /* 验证认证信息 */
    if (strcmp(request_protocol, protocol) != 0 || strcmp(request_token, token) != 0) {
        send_error(fd, 77, "control bridge authentication failed");
        return;
    }

    /* 验证操作是否在白名单中 */
    if (!valid_action(action)) {
        send_error(fd, 64, "unsupported control action");
        return;
    }

    /* 验证需要参数的操作是否提供了参数 */
    if (action_requires_argument(action) != has_arg) {
        send_error(fd, 64, "invalid control action argument");
        return;
    }

    /* 内容级校验：阻止 shell 元字符与跨目录路径 */
    if (has_arg && !valid_argument(action, argument)) {
        send_error(fd, 64, "control bridge rejected unsafe argument");
        return;
    }

    /* 执行操作 */
    if (strcmp(action, "box-api") == 0) {
        run_box_api(fd, argument);
    } else {
        run_action(fd, action, has_arg ? argument : NULL);
    }
}

/* ==============================================================================
 * 主函数
 * ============================================================================== */

/*
 * main - 控制桥主函数
 *
 * 功能：
 *   1. 忽略 SIGPIPE（避免写入已关闭连接时崩溃）
 *   2. 忽略 SIGCHLD（自动回收子进程，避免僵尸进程）
 *   3. 设置进程名为 "aghbridge"
 *   4. 创建 TCP 服务器监听 127.0.0.1:3001
 *   5. 循环接受连接，fork 子进程处理每个请求
 *
 * 安全设计：
 *   - 仅监听回环地址（127.0.0.1），不暴露到网络
 *   - 使用 token 认证
 *   - 白名单限制可执行的操作
 *   - 子进程隔离，单个请求崩溃不影响主进程
 */
static void bridge_event(const char *event, int error) {
    time_t now = time(NULL);
    struct tm local;
    char stamp[32] = "?";
    if (localtime_r(&now, &local)) strftime(stamp, sizeof(stamp), "%Y-%m-%d %H:%M:%S", &local);
    fprintf(stderr, "%s aghbridge pid=%d port=%d %s errno=%d %s\n",
            stamp, (int)getpid(), BRIDGE_PORT, event, error, error ? strerror(error) : "");
}

// Bound the entire round trip even if an unrelated listener stalls the read.
static int probe(void) {
    alarm(2);
    int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return 1;
    struct sockaddr_in addr = {.sin_family=AF_INET, .sin_port=htons(BRIDGE_PORT),
                               .sin_addr.s_addr=htonl(INADDR_LOOPBACK)};
    char reply[48], extra;
    int pid;
    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) ||
        send_all(fd, "AGH-PING\n", 9) != 0 || read_request(fd, reply, sizeof(reply)) ||
        sscanf(reply, "AGH-PONG %d%c", &pid, &extra) != 1 || pid < 2) return 1;
    printf("%d\n", pid);
    return 0;
}

// A failed health probe is not evidence that the previous socket was released.
static int port_free(void) {
    int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    int reuse = 1;
    struct sockaddr_in addr = {.sin_family=AF_INET, .sin_port=htons(BRIDGE_PORT),
                               .sin_addr.s_addr=htonl(INADDR_LOOPBACK)};
    if (fd < 0) return 1;
    int failed = setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse)) ||
        bind(fd, (struct sockaddr *)&addr, sizeof(addr)) || listen(fd, 1);
    close(fd);
    return failed ? 1 : 0;
}

// The installer can run inside a transient modules_update mount. Do not
// inherit any installer pipes, working directory or locks into service.sh.
static int launch_supervisor(const char *script) {
    if (script[0] != '/' || access(script, R_OK)) return 1;
    pid_t child = fork();
    if (child < 0) return 1;
    if (child) return 0;
    if (setsid() < 0 || chdir("/")) _exit(1);
    int nullfd = open("/dev/null", O_RDWR);
    if (nullfd < 0) _exit(1);
    for (int i = 0; i < 3; i++) if (dup2(nullfd, i) < 0) _exit(1);
    DIR *fds = opendir("/proc/self/fd");
    if (!fds) _exit(1);
    struct dirent *entry;
    while ((entry = readdir(fds))) {
        int fd = atoi(entry->d_name);
        if (fd > 2 && fd != dirfd(fds)) close(fd);
    }
    closedir(fds);
    signal(SIGCHLD, SIG_DFL);
    signal(SIGUSR1, SIG_DFL);
    execl("/system/bin/sh", "sh", script, (char *)NULL);
    _exit(127);
}

int main(int argc, char **argv) {
    if (argc == 2 && !strcmp(argv[1], "--port-free")) return port_free();
    if (argc == 3 && !strcmp(argv[1], "--launch-supervisor")) return launch_supervisor(argv[2]);
    if (argc == 2 && !strcmp(argv[1], "--probe")) return probe();
    if (argc != 1) return 64;
    int server;
    int reuse = 1;
    struct sockaddr_in address;

    /* 信号处理 */
    signal(SIGPIPE, SIG_IGN);                                  /* 忽略 SIGPIPE */
    signal(SIGCHLD, SIG_IGN);                                  /* 自动回收子进程 */

    /* 设置进程名 */
    prctl(PR_SET_NAME, "aghbridge", 0, 0, 0);

    /* 创建 TCP socket */
    server = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (server < 0) { bridge_event("socket failed", errno); return 1; }

    /* 设置 SO_REUSEADDR 允许快速重启 */
    setsockopt(server, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse));

    /* 绑定到回环地址 */
    memset(&address, 0, sizeof(address));
    address.sin_family = AF_INET;
    address.sin_port = htons(BRIDGE_PORT);
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (bind(server, (struct sockaddr *) &address, sizeof(address)) != 0) {
        bridge_event("bind failed", errno);
        close(server);
        return 2;
    }

    /* 开始监听 */
    if (listen(server, 32) != 0) {
        bridge_event("listen failed", errno);
        close(server);
        return 3;
    }

    bridge_event("listening", 0);
    /* 主循环：接受连接并处理 */
    for (;;) {
        int client = accept4(server, NULL, NULL, SOCK_CLOEXEC);
        if (client < 0) {
            if (errno == EINTR) continue;                      /* 被信号中断，重试 */
            bridge_event("accept failed", errno);
            sleep(1);
            continue;
        }

        /* fork 子进程处理客户端请求 */
        pid_t worker = fork();
        if (worker < 0) bridge_event("fork failed", errno);
        if (worker == 0) {
            prctl(PR_SET_NAME, "agh-worker", 0, 0, 0);
            signal(SIGCHLD, SIG_DFL);                          /* 子进程恢复默认处理 */
            close(server);                                     /* 关闭监听 socket */
            handle_client(client);                             /* 处理请求 */
            close(client);                                     /* 关闭客户端 socket */
            _exit(0);                                          /* 子进程退出 */
        }
        close(client);                                         /* 父进程关闭客户端 socket */
    }
}

