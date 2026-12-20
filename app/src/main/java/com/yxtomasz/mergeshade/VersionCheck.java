package com.yxtomasz.mergeshade;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * App 主界面的 GitHub Release 版本检测。
 *
 * 比较以 release 正文里的 versionCode（即 Num）为准；名称只用于显示和 [重要更新] 判定。
 * 发布新 release 时正文必须包含形如 `versionCode`: `26122001` 的字段，tag 使用 vX.Y.Z。
 */
final class VersionCheck {
    static final String RELEASES_PAGE = "https://github.com/YXTomasz/MergeShade/releases";
    private static final String LATEST_RELEASE_API =
            "https://api.github.com/repos/YXTomasz/MergeShade/releases/latest";
    private static final int MAX_RESPONSE_BYTES = 1024 * 1024;
    private static final Pattern SEMVER = Pattern.compile("(?i)(?:^|[^0-9])v?(\\d+)\\.(\\d+)\\.(\\d+)(?:[^0-9]|$)");
    private static final Pattern NUM = Pattern.compile(
            "(?i)[*`]*\\b(?:versionCode|version_code|Num)\\b[*`]*\\s*[:：=]\\s*[*`]*(\\d+)");

    static final class Info {
        final int num;
        final int major;
        final int minor;
        final int patch;
        final String versionName;
        final String releaseUrl;

        Info(int major, int minor, int patch, int num, String releaseUrl) {
            this.major = major;
            this.minor = minor;
            this.patch = patch;
            this.num = num;
            this.versionName = major + "." + minor + "." + patch;
            this.releaseUrl = releaseUrl;
        }

        String displayVersion() {
            return versionName + "(" + num + ")";
        }
    }

    private VersionCheck() {
    }

    static Info fetchLatest() throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(LATEST_RELEASE_API).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "MergeShade-App");
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("GitHub API HTTP " + code);
            }
            InputStream in = conn.getInputStream();
            byte[] raw = readLimited(in);
            return parseReleaseJson(new String(raw, StandardCharsets.UTF_8));
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
                if (out.size() > MAX_RESPONSE_BYTES) throw new IOException("GitHub API 响应过大");
            }
            return out.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 解析 GitHub /releases/latest 返回的 JSON。包级可见便于纯逻辑测试。 */
    static Info parseReleaseJson(String json) throws Exception {
        JSONObject root = new JSONObject(json);
        if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) {
            throw new IOException("latest release 不应为 draft/pre-release");
        }
        String tag = root.optString("tag_name", "").trim();
        Matcher vm = SEMVER.matcher(tag);
        if (!vm.find()) throw new IOException("Release tag 不是 vX.Y.Z: " + tag);
        int major = Integer.parseInt(vm.group(1));
        int minor = Integer.parseInt(vm.group(2));
        int patch = Integer.parseInt(vm.group(3));
        String body = root.optString("body", "");
        Matcher nm = NUM.matcher(body);
        if (!nm.find()) throw new IOException("Release 正文缺少 versionCode (Num)");
        int num;
        try {
            num = Integer.parseInt(nm.group(1));
        } catch (NumberFormatException e) {
            throw new IOException("Release versionCode 超出范围");
        }
        if (num <= 0) throw new IOException("Release versionCode 必须大于 0");
        String url = root.optString("html_url", "").trim();
        if (!url.startsWith("https://github.com/YXTomasz/MergeShade/releases/")) {
            url = RELEASES_PAGE;
        }
        return new Info(major, minor, patch, num, url);
    }

    /**
     * 按用户指定伪代码：最新主版本更大则重要；否则最新次版本更大则重要；
     * 两者都不大于当前版本时，即使 Z 更大也只是一般更新（[新版本] 仍然显示）。
     */
    static boolean isImportantUpdate(Info current, Info latest) {
        if (current == null || latest == null) return false;
        if (latest.major > current.major) {
            return true;
        }
        return latest.minor > current.minor;
    }

    /** 是否显示黄色 [新版本]：只比较 release 正文的 versionCode（Num）。 */
    static boolean isNewer(Info current, Info latest) {
        return current != null && latest != null && latest.num > current.num;
    }

    static Info currentFromPackage(String versionName, int versionCode) {
        try {
            String name = versionName == null ? "" : versionName.trim();
            Matcher m = SEMVER.matcher("v" + name);
            if (!m.find()) return null;
            return new Info(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                    Integer.parseInt(m.group(3)), versionCode, RELEASES_PAGE);
        } catch (Throwable t) {
            return null;
        }
    }
}
