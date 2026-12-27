package com.adguardhome.android;

import android.content.Context;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class ModuleControlClient {
    private static final String PROTOCOL = "AGHCTL/1";
    // The token is injected at build time by build.ps1 from a freshly
    // generated random source.  Never rely on a literal value here.
    private static final String TOKEN = BuildConstants.BRIDGE_TOKEN;
    private static final int PORT = 3001;
    private static final String PREFS = "bridge_state";
    private static final String KEY_TOKEN = "accepted_token";
    private static volatile Context appContext;

    public static void init(Context context) {
        if (context != null) appContext = context.getApplicationContext();
    }

    public Result execute(String action) throws IOException {
        return execute(action, null);
    }

    public Result execute(String action, String argument) throws IOException {
        if (!isAllowedAction(action)) throw new IllegalArgumentException("Unsupported control action");
        boolean requiresArgument = "apps-add".equals(action) || "apps-remove".equals(action) || "proxy-path-add".equals(action) || "proxy-path-delete".equals(action)
                || "proxy-subscription-set".equals(action) || "proxy-subscription-apply".equals(action)
                || "port-set".equals(action)
                || "box-config-set".equals(action) || "box-subs-set".equals(action) || "box-sub-update".equals(action)
                || "box-apps-set".equals(action) || "box-rules-set".equals(action)
                || "box-api".equals(action);
        if (requiresArgument != (argument != null && !argument.isEmpty())) {
            throw new IllegalArgumentException("Invalid control action argument");
        }
        String fallback = savedToken();
        String[] tokens = (fallback == null || fallback.equals(TOKEN))
                ? new String[] { TOKEN }
                : new String[] { TOKEN, fallback };
        Result lastAuthFailure = null;
        for (String candidate : tokens) {
            Result result = executeWithToken(action, argument, candidate);
            if (result.code == 77) {
                // 旧桥进程可能还在用上一个版本的 token,尝试保存过的 token。
                lastAuthFailure = result;
                continue;
            }
            if (candidate.equals(TOKEN)) {
                forgetSavedToken();
            } else {
                rememberToken(candidate);
            }
            return result;
        }
        return new Result(lastAuthFailure.code, "控制桥认证失败，请配套更新模块和管理器并重启设备");
    }

    private Socket connectBridge() throws IOException {
        for (int attempt = 0; ; attempt++) {
            Socket s = new Socket(java.net.Proxy.NO_PROXY);
            try {
                s.connect(new InetSocketAddress("127.0.0.1", PORT), 2000);
                return s;
            } catch (IOException e) {
                s.close();
                if (attempt == 1) {
                    String reason = e instanceof java.net.SocketTimeoutException ? "连接超时"
                            : e instanceof java.net.ConnectException ? "连接被拒绝" : "连接失败";
                    throw new IOException("本机控制桥 3001 " + reason + "，请检查模块状态", e);
                }
                android.os.SystemClock.sleep(200);
            }
        }
    }

    private Result executeWithToken(String action, String argument, String token) throws IOException {
        try (Socket socket = connectBridge()) {
            // Keep long operations (e.g. plugin installation) on their original deadline.
            boolean quick = "status".equals(action) || "port-get".equals(action);
            socket.setSoTimeout(quick ? 5000 : 180000);
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            writer.write(PROTOCOL);
            writer.write(' ');
            writer.write(token);
            writer.write(' ');
            writer.write(action);
            if (argument != null) {
                writer.write(' ');
                writer.write(argument);
            }
            writer.write('\n');
            writer.flush();

            BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String header = reader.readLine();
            if (header == null) {
                throw new IOException("控制桥连接已中断，请刷新查看实际运行状态");
            }
            if (!header.startsWith(PROTOCOL + " ")) {
                throw new IOException("模块控制桥返回了无效响应");
            }
            int code;
            try {
                code = Integer.parseInt(header.substring(PROTOCOL.length() + 1).trim());
            } catch (NumberFormatException exception) {
                throw new IOException("模块控制桥返回了无效状态码", exception);
            }
            StringBuilder output = new StringBuilder();
            char[] buffer = new char[512];
            int count;
            while ((count = reader.read(buffer)) != -1) output.append(buffer, 0, count);
            return new Result(code, output.toString());
        } catch (java.net.SocketTimeoutException timeout) {
            throw new IOException("控制桥响应超时，请刷新确认执行结果", timeout);
        }
    }

    private static void rememberToken(String token) {
        Context context = appContext;
        if (context == null || token == null || token.isEmpty()) return;
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_TOKEN, token).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void forgetSavedToken() {
        Context context = appContext;
        if (context == null) return;
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().remove(KEY_TOKEN).apply();
        } catch (Throwable ignored) {
        }
    }

    private static String savedToken() {
        Context context = appContext;
        if (context == null) return null;
        try {
            String value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TOKEN, null);
            if (value == null || value.isEmpty() || value.equals(TOKEN)) return null;
            return value;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private boolean isAllowedAction(String action) {
        return "dns-flush".equals(action) || "apps-add".equals(action) || "apps-remove".equals(action) || "apps-get".equals(action) || "apps-profiles".equals(action)
                || "start".equals(action) || "stop".equals(action) || "restart".equals(action)
                || "status".equals(action) || "rules".equals(action) || "recover".equals(action)
                || "filter-seed".equals(action)
                || "proxy-enable".equals(action) || "proxy-disable".equals(action)
                || "proxy-status".equals(action) || "proxy-sync".equals(action)
                || "proxy-paths".equals(action) || "proxy-path-add".equals(action)
                || "proxy-path-delete".equals(action) || "proxy-subscription".equals(action)
                || "proxy-subscription-set".equals(action) || "proxy-subscription-apply".equals(action)
                || "proxy-subscription-delete".equals(action)
                || "supervisor-start".equals(action) || "diagnose".equals(action) || "logs-clean".equals(action) || "logs-export".equals(action)
                || "port-set".equals(action) || "port-get".equals(action)
                || "box-start".equals(action) || "box-stop".equals(action)
                || "box-restart".equals(action) || "box-reload".equals(action)
                || "plugin-version".equals(action) || "plugin-status".equals(action) || "plugin-install".equals(action) || "plugin-remove".equals(action) || "box-history".equals(action) || "box-status".equals(action) || "box-config-get".equals(action)
                || "box-config-set".equals(action) || "box-subs-get".equals(action)
                || "box-subs-set".equals(action) || "box-sub-update".equals(action) || "box-apps-get".equals(action)
                || "box-apps-set".equals(action) || "box-rules-get".equals(action)
                || "box-rules-set".equals(action) || "box-logs".equals(action)
                || "box-check".equals(action) || "box-reset-config".equals(action)
                || "box-api".equals(action);
    }

    public static final class Result {
        public final int code;
        public final String output;

        Result(int code, String output) {
            this.code = code;
            this.output = output;
        }
    }
}
