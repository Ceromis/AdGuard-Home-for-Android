package com.adguardhome.android;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.regex.Pattern;
import org.json.JSONObject;

/**
 * Standalone root-side verifier compiled into module/system/etc/agh-tun-verify.jar.
 * Independent of the companion APK so customize.sh can safely delete the bundled APK
 * after pm install without breaking plugin installation or updates.
 */
public final class TunManifestVerifier {
    private static final String KEY = "MIIBojANBgkqhkiG9w0BAQEFAAOCAY8AMIIBigKCAYEA20Dr1gPBN2XK24b5kwW+kyWi9xAJfmaR6cPBvOLOuTzvoEjxBd0Rqti3QFgpmLczIl5lAuWYdmU4HT6Hg1yPR7KF6AelxnKci3KeDbPcmk0oizPwAmooml84lQ7Fj9ebIQxGJi03aEyxfHW6WwGFZRBuT19d27vqDF6XTUTamb91VjlHgXK5X/Q413clBJ3o8/pir4GQCOn0PoqM0HZttYpaHYpAqYbTkBFbZ2cmguFdc2lwKGIKscxdFGrIDA4vvrbxwv9uRI21I5kmydwgKRXCfwYwf5lQor7U9c0ccL3re01K3a9UR5fFMdKl0zZm1KoDuRe4hwOoDYg/n9XTVFYUyxsURCcGurt46LmPFP3LmAXYM0qZw1cHcjf136V9PNZkGAcLUFE9wNY7hBcHfAGykUnm0e4tNEpadwON7IdbfD3ZrdLyCO3hcg1m8jaz6XbdeuQwVT/mG6AOXZ5XqCsn3zvaRcw8H67zjxMCJQ+pCRIdBeb52Iu9t4Vsnd4VAgMBAAE=";
    private static final String[] FIELDS = {
        "id", "name", "version", "api", "abi", "core", "file", "sha256", "size", "minModuleVersionCode"
    };
    private static final Pattern VERSION_PATTERN = Pattern.compile("^[0-9]{1,5}(\\.[0-9]{1,5}){2}$");
    private static final Pattern HASH_PATTERN = Pattern.compile("^[0-9a-f]{64}$");
    private static final int MAX_MANIFEST_BYTES = 8192;
    private static final long MAX_ARCHIVE_BYTES = 48L * 1024L * 1024L;

    private TunManifestVerifier() {
    }

    private static final class VerifyException extends Exception {
        VerifyException(String message) {
            super(message);
        }
    }

    public static void main(String[] args) {
        try {
            if (args == null || args.length < 3) {
                throw new VerifyException("插件校验参数不完整");
            }
            String version = verify(
                new File(args[0]),
                new File(args[1]),
                parsePositiveInt(args[2], "无法识别主模块版本码"),
                args.length > 3 ? args[3] : null
            );
            System.out.println(version);
        } catch (VerifyException e) {
            System.err.println("AGH_VERIFY_ERR:" + e.getMessage());
            System.exit(1);
        } catch (Throwable t) {
            t.printStackTrace(System.err);
            System.exit(1);
        }
    }

    static String verify(File manifestFile, File archiveFile, int moduleVersionCode, String installedVersion)
            throws Exception {
        String raw = readUtf8Bounded(manifestFile, MAX_MANIFEST_BYTES);
        if (raw.isEmpty() || raw.length() > MAX_MANIFEST_BYTES) {
            throw new VerifyException("插件清单大小异常");
        }
        JSONObject json = new JSONObject(raw);
        StringBuilder payload = new StringBuilder();
        for (int i = 0; i < FIELDS.length; i++) {
            if (i > 0) payload.append('\n');
            if (!json.has(FIELDS[i]) || json.isNull(FIELDS[i])) {
                throw new VerifyException("插件清单缺少必要字段");
            }
            String value = String.valueOf(json.get(FIELDS[i]));
            for (int j = 0; j < value.length(); j++) {
                if (Character.isISOControl(value.charAt(j))) {
                    throw new VerifyException("插件清单包含非法字符");
                }
            }
            payload.append(value);
        }

        byte[] sigBytes = decodeBase64(json.getString("signature"));
        PublicKey key = KeyFactory.getInstance("RSA")
            .generatePublic(new X509EncodedKeySpec(decodeBase64(KEY)));
        Signature verifier = Signature.getInstance("SHA256withRSA");
        verifier.initVerify(key);
        verifier.update(payload.toString().getBytes(StandardCharsets.UTF_8));
        if (!verifier.verify(sigBytes)) {
            throw new VerifyException("插件清单签名无效");
        }

        if (!"tun".equals(json.getString("id"))
                || json.getInt("api") != 1
                || !"arm64-v8a".equals(json.getString("abi"))) {
            throw new VerifyException("插件与当前设备架构或接口不兼容");
        }

        int minModule = json.getInt("minModuleVersionCode");
        if (moduleVersionCode < minModule) {
            throw new VerifyException("需要主模块版本码 ≥ " + minModule + "，请先更新主模块");
        }

        String version = json.getString("version");
        String file = json.getString("file");
        long size = json.getLong("size");
        String expectedHash = json.getString("sha256");

        if (!VERSION_PATTERN.matcher(version).matches()
                || !("AGH-Mihomo-" + version + "-arm64.zip").equals(file)) {
            throw new VerifyException("插件版本或文件名格式无效");
        }
        if (size < 1L || size > MAX_ARCHIVE_BYTES) {
            throw new VerifyException("插件体积超出允许范围");
        }
        if (!HASH_PATTERN.matcher(expectedHash).matches()) {
            throw new VerifyException("插件清单校验摘要格式无效");
        }

        if (installedVersion != null && !installedVersion.trim().isEmpty()) {
            if (!newerThan(version, installedVersion.trim())) {
                throw new VerifyException("当前已是最新或更高版本（" + installedVersion.trim() + "）");
            }
        }

        verifyArchive(archiveFile, size, expectedHash);
        return version;
    }

    private static int parsePositiveInt(String raw, String errorMessage) throws VerifyException {
        if (raw == null) throw new VerifyException(errorMessage);
        try {
            int value = Integer.parseInt(raw.trim());
            if (value <= 0) throw new VerifyException(errorMessage);
            return value;
        } catch (NumberFormatException e) {
            throw new VerifyException(errorMessage);
        }
    }

    private static boolean newerThan(String candidate, String installed) {
        String[] a = candidate.split("\\.");
        String[] b = installed.split("\\.");
        if (a.length != 3 || b.length != 3) return false;
        try {
            for (int i = 0; i < 3; i++) {
                int av = Integer.parseInt(a[i]);
                int bv = Integer.parseInt(b[i]);
                if (av != bv) return av > bv;
            }
            return false;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static void verifyArchive(File archive, long expectedSize, String expectedHash)
            throws Exception {
        if (!archive.isFile() || archive.length() != expectedSize) {
            throw new VerifyException("插件大小与清单不符");
        }
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buf = new byte[65536];
        try (FileInputStream in = new FileInputStream(archive)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) digest.update(buf, 0, n);
            }
        }
        byte[] hash = digest.digest();
        char[] hex = new char[hash.length * 2];
        final char[] digits = "0123456789abcdef".toCharArray();
        for (int i = 0; i < hash.length; i++) {
            int v = hash[i] & 0xFF;
            hex[i * 2] = digits[v >>> 4];
            hex[i * 2 + 1] = digits[v & 0x0F];
        }
        if (!expectedHash.equals(new String(hex))) {
            throw new VerifyException("插件 SHA-256 校验失败");
        }
    }

    private static String readUtf8Bounded(File file, int maxBytes) throws IOException, VerifyException {
        if (!file.isFile()) {
            throw new VerifyException("缺少签名清单");
        }
        long length = file.length();
        if (length < 1L || length > maxBytes) {
            throw new VerifyException("插件清单大小异常");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) length);
        byte[] buf = new byte[4096];
        int total = 0;
        try (FileInputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                total += n;
                if (total > maxBytes) {
                    throw new VerifyException("插件清单大小异常");
                }
                if (n > 0) out.write(buf, 0, n);
            }
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static byte[] decodeBase64(String input) throws VerifyException {
        if (input == null) throw new VerifyException("插件清单签名格式无效");
        ByteArrayOutputStream out = new ByteArrayOutputStream((input.length() * 3) / 4);
        int[] q = new int[4];
        int qLen = 0;
        boolean seenPad = false;
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n') continue;
            int v;
            if (c >= 'A' && c <= 'Z') v = c - 'A';
            else if (c >= 'a' && c <= 'z') v = c - 'a' + 26;
            else if (c >= '0' && c <= '9') v = c - '0' + 52;
            else if (c == '+') v = 62;
            else if (c == '/') v = 63;
            else if (c == '=') v = -2;
            else throw new VerifyException("插件清单签名格式无效");

            if (seenPad && v != -2) throw new VerifyException("插件清单签名格式无效");
            if (v == -2) seenPad = true;
            q[qLen++] = v;
            if (qLen == 4) {
                if (q[0] < 0 || q[1] < 0) throw new VerifyException("插件清单签名格式无效");
                out.write((q[0] << 2) | (q[1] >> 4));
                if (q[2] >= 0) {
                    out.write(((q[1] & 0x0F) << 4) | (q[2] >> 2));
                    if (q[3] >= 0) {
                        out.write(((q[2] & 0x03) << 6) | q[3]);
                    }
                } else if (q[3] != -2) {
                    throw new VerifyException("插件清单签名格式无效");
                }
                qLen = 0;
            }
        }
        if (qLen != 0) throw new VerifyException("插件清单签名格式无效");
        return out.toByteArray();
    }
}
