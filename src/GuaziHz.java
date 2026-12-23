package com.github.catvod.spider;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 瓜子1080（瓜子HD）—— 自研协议复刻，零依赖对方 jar。
 *
 * 站点是 App 后端（包名 com.v54f07a912.t4ee50f184.dbb1e7669f20260721，Ver 3.0.4.8），
 * 全部走 POST + 表单，协议四层：
 *   1) 设备注册 /App/Authentication/Device/signUp → 返回加密的 {token, app_user_id}
 *   2) 请求参数 JSON 用随机 16 位 key/iv 做 AES/CBC 加密 → hex 大写 = request_key
 *      随机 key/iv 用内置 RSA 公钥（PKCS1）包成 {"iv":"..","key":".."} → base64 = keys
 *   3) signature = MD5("token_id=,token=<t>,phone_type=1,request_key=<rk>,app_id=1,time=<ts>,keys=<keys>" + 盐) 大写
 *   4) 响应 data.keys 用内置 RSA 私钥解出 {"key","iv"}，再 AES 解 data.response_key（hex）→ 明文 JSON
 *
 * 接口地图：
 *   首页     /App/IndexList/index      {pid:1}
 *   分类     /App/IndexList/indexList  {tid,page,pageSize:30,area:0,year:0,sort:d_id,sub}
 *   详情     /App/IndexPlay/playInfo   {token_id,vod_id,mobile_time,token}
 *   选集     /App/Resource/Vurl/show   {vurl_cloud_id:2,vod_d_id:<vod_id>}
 *   播放     /App/Resource/VurlDetail/showOne  <选集里给的 param 串>&resolution=xxx
 *   搜索     /App/Index/findMoreVod    {keywords,order_val:1}
 *
 * 注：对方 jar 里这套方法被 np/protect 虚拟化 + WuyiNative so 壳保护，本类不复用其任何字节码，
 * 算法全部按 dex 反汇编重写（AES/RSA/MD5/HMAC 都是标准库）。
 */
public class GuaziHz extends Spider {

    private static final String[] HOSTS = {
            "https://api.h27sq4f.com",
            "https://api.wbhxjjv.com",
            "https://apinew.uozvr.com",
            "https://sdapi.7wstgq6.com",
            "https://sdapi.e2wu4ht.com"
    };

    private static final String PUB = "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDUM5+/y8sPsWkd1/RQS64X259EUwxFXFE5HlA65MqrxnPs0JqoSRojSDy5QhwvROlaD6TwRQHKMY2OAZ6SnQeUJsChTEFIR9qUkwrs3/MVUMxjsv6JS6Oe/juclyJGTgVmDhB55EafXsD0SQYVj/QXXsxR6ewR5E2kL52yAAD4yQIDAQAB";

    private static final String PRIV = "MIICdgIBADANBgkqhkiG9w0BAQEFAASCAmAwggJcAgEAAoGAe6hKrWLi1zQmjTT1ozbE4QdFeJGNxubxld6GrFGximxfMsMB6BpJhpcTouAqywAFppiKetUBBbXwYsYU1wNr648XVmPmCMCy4rY8vdliFnbMUj086DU6Z+/oXBdWU3/b1G0DN3E9wULRSwcKZT3wj/cCI1vsCm3gj2R5SqkA9Y0CAwEAAQKBgAJH+4CxV0/zBVcLiBCHvSANm0l7HetybTh/j2p0Y1sTXro4ALwAaCTUeqdBjWiLSo9lNwDHFyq8zX90+gNxa7c5EqcWV9FmlVXr8VhfBzcZo1nXeNdXFT7tQ2yah/odtdcx+vRMSGJd1t/5k5bDd9wAvYdIDblMAg+wiKKZ5KcdAkEA1cCakEN4NexkF5tHPRrR6XOY/XHfkqXxEhMqmNbB9U34saTJnLWIHC8IXys6Qmzz30TtzCjuOqKRRy+FMM4TdwJBAJQZFPjsGC+RqcG5UvVMiMPhnwe/bXEehShK86yJK/g/UiKrO87h3aEu5gcJqBygTq3BBBoH2md3pr/W+hUMWBsCQQChfhTIrdDinKi6lRxrdBnn0Ohjg2cwuqK5zzU9p/N+S9x7Ck8wUI53DKm8jUJE8WAG7WLj/oCOWEh+ic6NIwTdAkEAj0X8nhx6AXsgCYRql1klbqtVmL8+95KZK7PnLWG/IfjQUy3pPGoSaZ7fdquG8bq8oyf5+dzjE/oTXcByS+6XRQJAP/5ciy1bL3NhUhsaOVy55MHXnPjdcTX0FaLi+ybXZIfIQ2P4rb19mVq1feMbCXhz+L1rG8oat5lYKfpe8k83ZA==";

    private static final String HMAC_KEY = "d6fc3a4a06adbde89223bvefedc24fecde188aaa9161";
    private static final String SALT = "*&zvdvdvddbfikkkumtmdwqppp?|4Y!s!2br";
    private static final String ALPHA = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
    private static final String UA = "okhttp/3.12.0";
    private static final String PKG = "com.v54f07a912.t4ee50f184.dbb1e7669f20260721";
    private static final String VER = "3.0.4.8";
    private static final String REFERER = "http://WJiZxLXA2.com/";

    private final SecureRandom rnd = new SecureRandom();
    private String base = HOSTS[0];
    private Context ctx;
    private SharedPreferences sp;
    private String token = "";
    private String tokenId = "";
    private String deviceId = "";
    private String deviceKey = "";
    private boolean authDone = false;
    private boolean authing = false;

    @Override
    public void init(Context context, String extend) {
        super.init(context, extend);
        ctx = context;
        if (context != null) {
            try {
                sp = context.getSharedPreferences("guazi_auth", 0);
                token = sp.getString("token", "");
                tokenId = sp.getString("token_id", "");
                deviceId = sp.getString("device_id", "");
                deviceKey = sp.getString("device_key", "");
            } catch (Throwable e) {
                SpiderDebug.log("GuaziHz prefs " + e);
            }
        }
        String s = extend == null ? "" : extend.trim();
        if (s.startsWith("http")) {
            int i = s.indexOf(' ');
            base = (i > 0 ? s.substring(0, i) : s).trim();
            while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        }
    }

    /* ==================== 加解密 ==================== */

    private static byte[] hex2bytes(String hex) {
        int n = hex.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String bytes2hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            String h = Integer.toHexString(x & 0xFF);
            if (h.length() == 1) sb.append('0');
            sb.append(h);
        }
        return sb.toString();
    }

    private String rand(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(ALPHA.charAt(rnd.nextInt(ALPHA.length())));
        return sb.toString();
    }

    private static byte[] aes(byte[] data, byte[] key, byte[] iv, int mode) throws Exception {
        SecretKeySpec ks = new SecretKeySpec(key, "AES");
        Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
        c.init(mode, ks, new IvParameterSpec(iv));
        return c.doFinal(data);
    }

    private static String rsaEnc(String plain) throws Exception {
        byte[] der = Base64.decode(PUB, Base64.DEFAULT);
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.ENCRYPT_MODE, KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der)));
        return Base64.encodeToString(c.doFinal(plain.getBytes("UTF-8")), Base64.NO_WRAP);
    }

    private static String rsaDec(String b64) throws Exception {
        byte[] der = Base64.decode(PRIV, Base64.DEFAULT);
        Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(Cipher.DECRYPT_MODE, KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der)));
        return new String(c.doFinal(Base64.decode(b64, Base64.DEFAULT)), "UTF-8");
    }

    private static String md5(String s) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(s.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte b : d) {
            String h = Integer.toHexString(b & 0xFF);
            if (h.length() == 1) sb.append('0');
            sb.append(h);
        }
        return sb.toString();
    }

    /** 设备指纹：HMAC-SHA1(内置 key, 时间+随机+协议位+android_id 哈希) */
    private String deviceFingerprint() {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bos.write(int4((int) (System.currentTimeMillis() / 1000)));
            bos.write(int4(rnd.nextInt()));
            bos.write(3);
            bos.write(0);
            String aid = "1a2b3c4d5e6f7g8h";
            try {
                if (ctx != null) {
                    String real = android.provider.Settings.Secure.getString(ctx.getContentResolver(), "android_id");
                    if (real != null && !real.isEmpty()) aid = real;
                }
            } catch (Throwable ignored) {
            }
            bos.write(int4(aid.hashCode()));
            byte[] raw = bos.toByteArray();
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(HMAC_KEY.getBytes("UTF-8"), "HmacSHA1"));
            String b64 = Base64.encodeToString(mac.doFinal(raw), Base64.NO_WRAP);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(raw);
            out.write(int4(b64.hashCode()));
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable e) {
            SpiderDebug.log("GuaziHz fingerprint " + e);
            return "";
        }
    }

    private static byte[] int4(int v) {
        return new byte[]{(byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v};
    }

    private String phoneModel() {
        String m = "";
        try {
            m = (android.os.Build.MANUFACTURER + "-" + android.os.Build.MODEL).toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
        }
        return m.isEmpty() ? "android-android" : m;
    }

    /* ==================== 请求 ==================== */

    private String post(String url, String form, Map<String, String> headers) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            for (Map.Entry<String, String> e : headers.entrySet()) conn.setRequestProperty(e.getKey(), e.getValue());
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            OutputStream os = conn.getOutputStream();
            os.write(form.getBytes("UTF-8"));
            os.flush();
            os.close();
            InputStream in = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) return "";
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 一次签名请求，返回解密后的明文 JSON；code != 200 抛异常 */
    private JSONObject api(String path, JSONObject params) throws Exception {
        if (!authing) ensureAuth();
        String key = rand(16);
        String iv = rand(16);
        String rk = bytes2hex(aes(params.toString().getBytes("UTF-8"), key.getBytes("UTF-8"), iv.getBytes("UTF-8"), Cipher.ENCRYPT_MODE)).toUpperCase(Locale.ROOT);
        String keys = rsaEnc("{\"iv\":\"" + iv + "\",\"key\":\"" + key + "\"}");
        String ts = String.valueOf(System.currentTimeMillis() / 1000);
        String src = "token_id=,token=" + token + ",phone_type=1,request_key=" + rk + ",app_id=1,time=" + ts + ",keys=" + keys + SALT;
        String sign = md5(src).toUpperCase(Locale.ROOT);
        StringBuilder form = new StringBuilder();
        form.append("token=").append(URLEncoder.encode(token, "UTF-8"))
                .append("&token_id=&phone_type=1&time=").append(ts)
                .append("&phone_model=").append(URLEncoder.encode(phoneModel(), "UTF-8"))
                .append("&keys=").append(URLEncoder.encode(keys, "UTF-8"))
                .append("&request_key=").append(rk)
                .append("&signature=").append(sign)
                .append("&app_id=1&ad_version=1");

        Map<String, String> h = new LinkedHashMap<>();
        h.put("User-Agent", UA);
        h.put("code", "GZ0313");
        h.put("deviceId", deviceId);
        h.put("lang", "zh_cn");
        h.put("Cache-Control", "no-cache");
        h.put("Version", "2606029");
        h.put("PackageName", PKG);
        h.put("Ver", VER);
        h.put("api-ver", VER);

        String text = null;
        Exception last = null;
        String[] order = hosts();
        for (String host : order) {
            try {
                text = post(host + path, form.toString(), h);
                if (text != null && text.startsWith("{")) {
                    base = host;
                    break;
                }
                last = new Exception("bad body " + (text == null ? "" : text.substring(0, Math.min(60, text.length()))));
                text = null;
            } catch (Exception e) {
                last = e;
            }
        }
        if (text == null) throw last == null ? new Exception("empty") : last;

        JSONObject root = new JSONObject(text);
        int code = root.optInt("code", -1);
        String msg = root.optString("msg", "");
        JSONObject data = root.optJSONObject("data");
        if (data == null) {
            if (code != 200) throw new Exception(msg.isEmpty() ? ("code " + code) : msg);
            return new JSONObject();
        }
        String keysB64 = data.optString("keys", "");
        String respKey = data.optString("response_key", "");
        if (keysB64.isEmpty() || respKey.isEmpty()) {
            if (code != 200) throw new Exception(msg.isEmpty() ? ("code " + code) : msg);
            return new JSONObject();
        }
        JSONObject kv = new JSONObject(rsaDec(keysB64));
        byte[] plain = aes(hex2bytes(respKey), kv.optString("key").getBytes("UTF-8"), kv.optString("iv").getBytes("UTF-8"), Cipher.DECRYPT_MODE);
        JSONObject out = new JSONObject(new String(plain, "UTF-8"));
        if (code != 200) throw new ApiError(msg, code);
        return out;
    }

    private String[] hosts() {
        List<String> list = new ArrayList<>();
        if (base != null && base.startsWith("http")) list.add(base);
        for (String h : HOSTS) if (!list.contains(h)) list.add(h);
        return list.toArray(new String[0]);
    }

    private static class ApiError extends Exception {
        final int code;

        ApiError(String msg, int code) {
            super(msg);
            this.code = code;
        }
    }

    /* ==================== 鉴权 ==================== */

    private void ensureAuth() {
        if (authDone && !token.isEmpty()) return;
        synchronized (GuaziHz.class) {
            if (authDone && !token.isEmpty()) return;
            authing = true;
            if (!token.isEmpty()) {
                try {
                    refresh();
                    authDone = true;
                    return;
                } catch (Throwable e) {
                    SpiderDebug.log("GuaziHz refresh fail " + e);
                }
            }
            if (deviceId.isEmpty() || deviceKey.isEmpty()) newDevice();
            try {
                signUp();
            } catch (Throwable e) {
                SpiderDebug.log("GuaziHz signUp fail " + e);
                try {
                    signIn();
                } catch (Throwable e2) {
                    SpiderDebug.log("GuaziHz signIn fail " + e2);
                    newDevice();
                    try {
                        signUp();
                    } catch (Throwable e3) {
                        SpiderDebug.log("GuaziHz signUp2 fail " + e3);
                    }
                }
            }
            authDone = !token.isEmpty();
            authing = false;
        }
    }

    private void newDevice() {
        deviceId = String.valueOf(864150060000000L + rnd.nextInt(10000));
        byte[] b = new byte[20];
        rnd.nextBytes(b);
        deviceKey = bytes2hex(b).toUpperCase(Locale.ROOT);
        token = "";
        tokenId = "";
        save();
    }

    private void signUp() throws Exception {
        JSONObject p = new JSONObject();
        p.put("new_key", deviceKey);
        p.put("old_key", deviceFingerprint());
        p.put("phone_type", 1);
        p.put("code", "");
        JSONObject r = api("/App/Authentication/Device/signUp", p);
        takeToken(r);
    }

    private void signIn() throws Exception {
        JSONObject p = new JSONObject();
        p.put("new_key", deviceKey);
        p.put("old_key", deviceFingerprint());
        JSONObject r = api("/App/Authentication/Device/signIn", p);
        takeToken(r);
    }

    private void refresh() throws Exception {
        JSONObject r = api("/App/Authentication/Authenticator/refresh", new JSONObject());
        takeToken(r);
    }

    private void takeToken(JSONObject r) {
        String t = r.optString("token", "");
        if (!t.isEmpty()) {
            token = t;
            tokenId = r.optString("token_id", tokenId);
            save();
        }
    }

    private void save() {
        if (sp == null) return;
        try {
            sp.edit().putString("token", token).putString("token_id", tokenId)
                    .putString("device_id", deviceId).putString("device_key", deviceKey).apply();
        } catch (Throwable ignored) {
        }
    }

    /* ==================== 数据映射 ==================== */

    private static JSONObject video(String id, String name, String pic, String remark) {
        JSONObject o = new JSONObject();
        try {
            o.put("vod_id", id == null ? "" : id);
            o.put("vod_name", name == null ? "" : name);
            o.put("vod_pic", picFix(pic));
            o.put("vod_remarks", remark == null ? "" : remark);
        } catch (Throwable ignored) {
        }
        return o;
    }

    /** 图床 images.67c6c7a.com 在部分网络下 TLS 走不通（IPv6 优先/单 IP 掉线），http 反而稳定 */
    private static String picFix(String url) {
        if (url == null || url.isEmpty()) return "";
        if (url.startsWith("https://images.67c6c7a.com")) return "http://" + url.substring(8);
        return url;
    }

    private static String opt(JSONObject o, String k) {
        if (o == null) return "";
        String v = o.optString(k, "");
        if (v.isEmpty() || "null".equals(v)) return "";
        return v;
    }

    /** indexList / findMoreVod 的 list 都是标准 vod 数组 */
    private JSONArray mapList(JSONArray list) {
        JSONArray out = new JSONArray();
        if (list == null) return out;
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) continue;
            String remark = opt(o, "new_continue");
            if (remark.isEmpty()) remark = opt(o, "vod_title");
            if (remark.isEmpty() || "0".equals(remark)) remark = opt(o, "vod_continu");
            if ("0".equals(remark)) remark = "";
            out.put(video(opt(o, "vod_id"), opt(o, "vod_name"), opt(o, "vod_pic"), remark));
        }
        return out;
    }

    /* ==================== Spider ==================== */

    @Override
    public String homeContent(boolean filter) {
        JSONObject out = new JSONObject();
        try {
            String[][] cls = {{"1", "电影"}, {"2", "国产剧"}, {"4", "动漫"}, {"64", "短剧"}, {"3", "综艺"}, {"5", "海外剧"}};
            JSONArray arr = new JSONArray();
            for (String[] c : cls) {
                JSONObject o = new JSONObject();
                o.put("type_id", c[0]);
                o.put("type_name", c[1]);
                arr.put(o);
            }
            out.put("class", arr);
            out.put("filters", new JSONObject());
        } catch (Throwable e) {
            SpiderDebug.log("GuaziHz home " + e);
        }
        return out.toString();
    }

    @Override
    public String homeVideoContent() {
        JSONObject out = new JSONObject();
        try {
            JSONObject p = new JSONObject();
            p.put("pid", "1");
            JSONObject r = api("/App/IndexList/index", p);
            JSONArray groups = r.optJSONArray("list");
            JSONArray list = new JSONArray();
            if (groups != null) {
                for (int i = 0; i < groups.length(); i++) {
                    JSONObject g = groups.optJSONObject(i);
                    if (g == null) continue;
                    JSONArray sub = g.optJSONArray("list");
                    if (sub == null) continue;
                    for (int j = 0; j < sub.length(); j++) {
                        JSONObject o = sub.optJSONObject(j);
                        if (o == null) continue;
                        String remark = opt(o, "new_continue");
                        if (remark.isEmpty()) remark = opt(o, "cf_name");
                        String name = opt(o, "vod_name");
                        if (name.isEmpty()) name = opt(o, "c_name");
                        String pic = opt(o, "vod_pic");
                        if (pic.isEmpty()) pic = opt(o, "c_pic");
                        list.put(video(opt(o, "vod_id"), name, pic, remark));
                    }
                }
            }
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("GuaziHz homeVideo " + e);
        }
        return out.toString();
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, java.util.HashMap<String, String> extend) {
        JSONObject out = new JSONObject();
        int page = 1;
        try {
            page = Integer.parseInt(pg);
        } catch (Throwable ignored) {
        }
        try {
            JSONObject p = new JSONObject();
            p.put("tid", tid == null ? "1" : tid);
            p.put("page", String.valueOf(page));
            p.put("pageSize", "30");
            p.put("area", extend != null && extend.containsKey("area") ? extend.get("area") : "0");
            p.put("year", extend != null && extend.containsKey("year") ? extend.get("year") : "0");
            p.put("sort", extend != null && extend.containsKey("sort") ? extend.get("sort") : "d_id");
            p.put("sub", extend != null && extend.containsKey("sub") ? extend.get("sub") : "");
            JSONObject r = api("/App/IndexList/indexList", p);
            int total = r.optInt("total", 0);
            out.put("page", page);
            out.put("pagecount", total <= 0 ? 9999 : (total + 29) / 30);
            out.put("limit", 30);
            out.put("total", total);
            out.put("list", mapList(r.optJSONArray("list")));
        } catch (Throwable e) {
            SpiderDebug.log("GuaziHz category " + e);
            try {
                out.put("list", new JSONArray());
            } catch (Throwable ignored) {
            }
        }
        return out.toString();
    }

    @Override
    public String detailContent(List<String> ids) {
        JSONObject out = new JSONObject();
        try {
            String vid = ids.get(0);
            JSONObject p = new JSONObject();
            p.put("token_id", tokenId);
            p.put("vod_id", vid);
            p.put("mobile_time", String.valueOf(System.currentTimeMillis() / 1000));
            p.put("token", token);
            JSONObject info = api("/App/IndexPlay/playInfo", p).optJSONObject("vodInfo");
            if (info == null) info = new JSONObject();

            JSONObject q = new JSONObject();
            q.put("vurl_cloud_id", "2");
            q.put("vod_d_id", vid);
            JSONObject vurl = api("/App/Resource/Vurl/show", q);

            JSONObject vod = video(vid, opt(info, "vod_name"), opt(info, "vod_pic"), opt(info, "new_continue"));
            // 对方 App 会在封面后拼 @User-Agent=Dalvik/2.1.0，fongmi 会把它当成 URL 一部分导致 404，这里不要
            vod.put("vod_pic", picFix(opt(info, "vod_pic")));
            vit(vod, "vod_year", opt(info, "vod_year"));
            vit(vod, "vod_area", opt(info, "vod_area"));
            vit(vod, "vod_actor", opt(info, "vod_actor"));
            vit(vod, "vod_director", opt(info, "vod_director"));
            vit(vod, "vod_content", opt(info, "vod_use_content"));
            JSONArray tags = info.optJSONArray("videoTag");
            if (tags != null) vit(vod, "vod_tag", tags.join(",").replace("\"", ""));
            vit(vod, "type_name", tags != null && tags.length() > 0 ? tags.optString(0) : "");

            StringBuilder names = new StringBuilder();
            JSONArray epList = vurl.optJSONArray("list");
            if (epList != null) {
                for (int i = 0; i < epList.length(); i++) {
                    JSONObject ep = epList.optJSONObject(i);
                    if (ep == null) continue;
                    String title = opt(ep, "title");
                    if (title.isEmpty()) title = String.valueOf(i + 1);
                    String[] pick = pickParam(ep);
                    if (pick[0].isEmpty()) continue;
                    if (names.length() > 0) names.append('#');
                    names.append(title).append('$').append(pick[0]).append("||").append(pick[1]);
                }
            }
            if (names.length() > 0) {
                vit(vod, "vod_play_from", "瓜子");
                vit(vod, "vod_play_url", names.toString());
            }
            JSONArray list = new JSONArray();
            list.put(vod);
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("GuaziHz detail " + e);
        }
        return out.toString();
    }

    /** 从选集的 play 里挑一个可用清晰度，返回 [param, resolution] */
    private String[] pickParam(JSONObject ep) {
        for (String res : new String[]{"1080", "720", "480"}) {
            JSONObject play = ep.optJSONObject("play");
            if (play == null) continue;
            JSONObject o = play.optJSONObject(res);
            if (o == null) continue;
            String param = o.optString("param", "");
            if (!param.isEmpty()) return new String[]{param, res};
        }
        String def = ep.optString("default_param", "");
        if (!def.isEmpty()) return new String[]{def, ep.optString("default_resolution", "1080")};
        return new String[]{"", ""};
    }

    private static void vit(JSONObject o, String k, String v) {
        try {
            o.put(k, v == null ? "" : v);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return search(key);
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) {
        return search(key);
    }

    private String search(String key) {
        JSONObject out = new JSONObject();
        try {
            JSONObject p = new JSONObject();
            p.put("keywords", key);
            p.put("order_val", "1");
            JSONObject r = api("/App/Index/findMoreVod", p);
            out.put("list", mapList(r.optJSONArray("list")));
        } catch (Throwable e) {
            SpiderDebug.log("GuaziHz search " + e);
            try {
                out.put("list", new JSONArray());
            } catch (Throwable ignored) {
            }
        }
        return out.toString();
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        JSONObject out = new JSONObject();
        try {
            String raw = id == null ? "" : id.trim();
            String resolution = "1080";
            int sep = raw.indexOf("||");
            if (sep > 0) {
                resolution = raw.substring(sep + 2);
                raw = raw.substring(0, sep);
            }
            JSONObject p = new JSONObject();
            for (String kv : raw.split("&")) {
                int i = kv.indexOf('=');
                if (i <= 0) continue;
                String k = kv.substring(0, i);
                if ("vod_id".equals(k)) k = "vod_d_id";
                p.put(k, kv.substring(i + 1));
            }
            p.put("resolution", resolution);
            JSONObject r = api("/App/Resource/VurlDetail/showOne", p);
            String url = r.optString("url", "");
            out.put("parse", 0);
            out.put("playUrl", "");
            out.put("url", url);
            JSONObject header = new JSONObject();
            header.put("User-Agent", UA);
            header.put("Referer", REFERER);
            out.put("header", header.toString());
            if (url.isEmpty()) SpiderDebug.log("GuaziHz play empty " + raw);
        } catch (Throwable e) {
            SpiderDebug.log("GuaziHz play " + e);
        }
        return out.toString();
    }
}
