package com.github.catvod.spider;

import android.content.Context;

import com.github.catvod.crawler.Spider;
import com.github.catvod.crawler.SpiderDebug;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 通用「苹果CMS V10 JSON 接口」转发器。
 *
 * 存在的唯一理由：这类站点的 /api.php/provide/vod/ 返回的 vod_pic 是相对路径
 * （形如 upload/vod/20230117-5/xxx.jpg），而 fongmi 的 type:1 站点解析后不会补域名，
 * Glide 拿到相对路径直接加载失败，封面只剩 App 用片名首字生成的彩色占位块。
 * 这里把图片补成绝对地址后原样透传，播放链接不动。
 *
 * 用法：666.json 里
 *   { "type": 3, "api": "csp_MacCms", "ext": "https://www.yinhuadm.cc" }
 * ext 直接给站点根域名即可（也兼容 {"site":"https://..."} 这种 JSON 写法）。
 */
public class MacCms extends Spider {

    private static final String UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final Pattern P_URL = Pattern.compile("https?://[^\"'\\s,}]+");

    private String base = "https://www.yinhuadm.cc";

    @Override
    public void init(Context context, String extend) {
        super.init(context, extend);
        if (extend == null) return;
        String s = extend.trim();
        if (s.isEmpty()) return;
        Matcher m = P_URL.matcher(s);
        if (m.find()) base = trimEnd(m.group());
    }

    /* ==================== http ==================== */

    private String fetch(String url) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestMethod("GET");
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "application/json,text/plain,*/*");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Referer", base + "/");
            int code = conn.getResponseCode();
            InputStream in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) return "";
            String text = new String(readAll(in), "UTF-8");
            if (code >= 400) SpiderDebug.log("MacCms http " + code + " " + url);
            return text;
        } catch (Throwable e) {
            SpiderDebug.log("MacCms fetch fail " + url + " : " + e);
            return "";
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }

    private JSONObject api(String query) {
        String text = fetch(base + "/api.php/provide/vod/?" + query);
        if (text == null || text.trim().isEmpty()) return null;
        try {
            return new JSONObject(text);
        } catch (Throwable e) {
            SpiderDebug.log("MacCms json fail : " + e + " / head=" + head(text));
            return null;
        }
    }

    /* ==================== helpers ==================== */

    private static String head(String s) {
        s = s.replace('\n', ' ').replace('\r', ' ').trim();
        return s.length() > 120 ? s.substring(0, 120) : s;
    }

    private static String trimEnd(String s) {
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    /** 相对图片路径补全成绝对地址（这是本类唯一的实质改动） */
    private String pic(String p) {
        if (p == null) return "";
        p = p.trim();
        if (p.isEmpty() || "null".equals(p)) return "";
        if (p.startsWith("//")) return "https:" + p;
        if (p.startsWith("http")) return p;
        if (p.startsWith("./")) p = p.substring(2);
        if (p.startsWith("/")) return base + p;
        return base + "/" + p;
    }

    private static String txt(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) return "";
        String s = o.optString(key, "");
        if (s == null || "null".equals(s)) return "";
        return s.trim();
    }

    /** 列表项统一整形：补图 + 去掉字符串 "null" */
    private JSONArray fixList(JSONArray src) {
        JSONArray out = new JSONArray();
        if (src == null) return out;
        for (int i = 0; i < src.length(); i++) {
            JSONObject o = src.optJSONObject(i);
            if (o == null) continue;
            JSONObject v = new JSONObject();
            try {
                v.put("vod_id", o.optString("vod_id", ""));
                v.put("vod_name", txt(o, "vod_name"));
                v.put("vod_pic", pic(txt(o, "vod_pic")));
                v.put("vod_remarks", txt(o, "vod_remarks"));
                String year = txt(o, "vod_year");
                if (v.optString("vod_remarks").isEmpty() && !year.isEmpty()) v.put("vod_remarks", year);
                if (!txt(o, "type_name").isEmpty()) v.put("type_name", txt(o, "type_name"));
                if (!txt(o, "type_id").isEmpty()) v.put("type_id", txt(o, "type_id"));
                // 详情页才有的字段，存在就一起带过去
                for (String k : new String[]{"vod_play_from", "vod_play_url", "vod_content",
                        "vod_actor", "vod_director", "vod_area", "vod_year", "vod_lang",
                        "vod_score", "vod_time", "vod_total", "vod_serial"}) {
                    if (o.has(k) && !o.isNull(k)) {
                        String val = o.optString(k, "");
                        if (val != null && !"null".equals(val)) v.put(k, val);
                    }
                }
            } catch (Throwable ignored) {
            }
            out.put(v);
        }
        return out;
    }

    private static int intOf(JSONObject o, String key, int def) {
        if (o == null || !o.has(key)) return def;
        String s = o.optString(key, "");
        try {
            return (int) Double.parseDouble(s);
        } catch (Throwable e) {
            return def;
        }
    }

    /* ==================== spider api ==================== */

    @Override
    public String homeContent(boolean filter) {
        JSONObject out = new JSONObject();
        try {
            JSONObject list = api("ac=list");
            JSONArray classes = list == null ? null : list.optJSONArray("class");
            if (classes == null || classes.length() == 0) {
                classes = new JSONArray();
                // 兜底：站点不给 class 时用常见动漫分类
                String[][] def = {{"1", "动漫"}, {"9", "国产动漫"}, {"10", "日本动漫"}, {"11", "欧美动漫"}, {"12", "港台动漫"}};
                for (String[] d : def) {
                    JSONObject c = new JSONObject();
                    c.put("type_id", d[0]);
                    c.put("type_name", d[1]);
                    classes.put(c);
                }
            }
            out.put("class", classes);
            // ac=list 的 list 没有 vod_pic，首页必须走 ac=detail 才有图
            JSONObject home = api("ac=detail&pg=1");
            out.put("list", fixList(home == null ? null : home.optJSONArray("list")));
            out.put("filters", new JSONObject());
        } catch (Throwable e) {
            SpiderDebug.log("MacCms home err " + e);
        }
        return out.toString();
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        JSONObject out = new JSONObject();
        try {
            int page = 1;
            try {
                page = Integer.parseInt(pg);
            } catch (Throwable ignored) {
            }
            JSONObject d = api("ac=detail&t=" + tid + "&pg=" + page);
            JSONArray list = fixList(d == null ? null : d.optJSONArray("list"));
            int pagecount = intOf(d, "pagecount", 1);
            if (pagecount < 1) pagecount = 1;
            out.put("page", page);
            out.put("pagecount", pagecount);
            out.put("limit", intOf(d, "limit", list.length()));
            out.put("total", intOf(d, "total", 0));
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("MacCms category err " + e);
        }
        return out.toString();
    }

    @Override
    public String detailContent(List<String> ids) {
        JSONObject out = new JSONObject();
        try {
            if (ids == null || ids.isEmpty()) return out.put("list", new JSONArray()).toString();
            StringBuilder sb = new StringBuilder();
            for (String id : ids) {
                if (id == null) continue;
                if (sb.length() > 0) sb.append(",");
                sb.append(id.trim());
            }
            JSONObject d = api("ac=detail&ids=" + sb);
            out.put("list", fixList(d == null ? null : d.optJSONArray("list")));
        } catch (Throwable e) {
            SpiderDebug.log("MacCms detail err " + e);
        }
        return out.toString();
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) {
        JSONObject out = new JSONObject();
        try {
            int page = 1;
            try {
                page = Integer.parseInt(pg);
            } catch (Throwable ignored) {
            }
            String wd = URLEncoder.encode(key == null ? "" : key, "UTF-8");
            JSONObject d = api("ac=detail&wd=" + wd + "&pg=" + page);
            JSONArray list = fixList(d == null ? null : d.optJSONArray("list"));
            int pagecount = intOf(d, "pagecount", 1);
            out.put("page", page);
            out.put("pagecount", pagecount < 1 ? 1 : pagecount);
            out.put("limit", intOf(d, "limit", list.length()));
            out.put("total", intOf(d, "total", 0));
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("MacCms search err " + e);
        }
        return out.toString();
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        JSONObject out = new JSONObject();
        try {
            String url = id == null ? "" : id.trim();
            out.put("parse", 0);
            out.put("flag", flag == null ? "" : flag);
            out.put("url", url);
            out.put("header", "");
        } catch (Throwable e) {
            SpiderDebug.log("MacCms play err " + e);
        }
        return out.toString();
    }
}
