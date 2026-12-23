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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * vdm5（stui 骨架的苹果CMS 站，站源名 "wedm"）爬虫。
 *
 * 站点特征：
 *  - 伪静态：详情 /vodetail_{slug}.html、播放 /dmplay_{slug}-{sid}-{ep}.html、分类 /show_{type}--------{pg}---.html
 *  - 首页/列表接口：/index.php/ajax/data?mid=1&limit=10&page=N（limit 被站点写死成 10，取两页凑 20 条）
 *  - 搜索接口：/index.php/ajax/suggest?mid=1&wd=&limit=50（返回 id/name/pic/en，en 就是 slug）
 *  - vod_id 统一用 slug（vod_en），详情只用 slug 就能定位
 *  - 播放页里 player_aaaa 的 encrypt=0 直接给 m3u8
 */
public class Vdm5 extends Spider {

    private static final String UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final Pattern P_URL = Pattern.compile("https?://[^\"'\\s,}]+");

    private static final Pattern P_CLASS = Pattern.compile("<a href=\"/type_([A-Za-z0-9_]+)\\.html\">([^<]+)</a>");
    private static final Pattern P_CARD = Pattern.compile("class=\"stui-vodlist__thumb[^\"]*\" href=\"/vodetail_([^\"]+?)\\.html\" title=\"([^\"]*)\"");
    private static final Pattern P_IMG = Pattern.compile("(?:data-original|data-src|src)=\"([^\"]+)\"");
    private static final Pattern P_NOTE = Pattern.compile("class=\"pic-text[^\"]*\"[^>]*>([^<]*)<");
    private static final Pattern P_NUM = Pattern.compile("<span class=\"num\">(\\d+)/(\\d+)</span>");
    private static final Pattern P_LAST = Pattern.compile("href=\"/show_[^\"]*?-(\\d+)---\\.html\"[^>]*>尾页");
    private static final Pattern P_H1 = Pattern.compile("<h1 class=\"title\">([^<]+)");
    private static final Pattern P_INTRO = Pattern.compile("<span class=\"left text-muted\">\\s*简介[：:]\\s*</span>(.*?)</p>", Pattern.DOTALL);
    private static final Pattern P_PBLOCK = Pattern.compile("<p class=\"data[^\"]*\">(.*?)</p>", Pattern.DOTALL);
    private static final Pattern P_LABEL = Pattern.compile("<span class=\"[^\"]*text-muted[^\"]*\">([^<：:]{1,6})[：:]?</span>");
    private static final Pattern P_LINE = Pattern.compile("<div class=\"stui-pannel-box b playlist mb\">(.*?)(?=<div class=\"stui-pannel-box b playlist mb\">|<div class=\"stui-pannel stui-pannel-bg clearfix\" id=\"desc\">)", Pattern.DOTALL);
    private static final Pattern P_LINE_NAME = Pattern.compile("<h3 class=\"title\">(?:<img[^>]*/>)?\\s*([^<]+?)\\s*</h3>");
    private static final Pattern P_EP = Pattern.compile("<a href=\"([^\"]+)\"[^>]*>([^<]+)</a>");
    private static final Pattern P_TAG = Pattern.compile("<[^>]+>");

    private String base = "https://www.vdm5.com";

    @Override
    public void init(Context context, String extend) {
        super.init(context, extend);
        if (extend == null) return;
        String s = extend.trim();
        if (s.isEmpty()) return;
        Matcher m = P_URL.matcher(s);
        if (m.find()) {
            String u = m.group();
            while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
            base = u;
        }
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
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Referer", base + "/");
            int code = conn.getResponseCode();
            InputStream in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) return "";
            String text = new String(readAll(in), "UTF-8");
            if (code >= 400) SpiderDebug.log("Vdm5 http " + code + " " + url);
            return text;
        } catch (Throwable e) {
            SpiderDebug.log("Vdm5 fetch fail " + url + " : " + e);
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

    /* ==================== helpers ==================== */

    private String pic(String p) {
        if (p == null) return "";
        p = p.trim();
        if (p.isEmpty() || "null".equals(p) || "/".equals(p)) return "";
        if (p.startsWith("//")) return "https:" + p;
        if (p.startsWith("http")) return p;
        if (p.startsWith("/")) return base + p;
        return base + "/" + p;
    }

    private static String strip(String s) {
        if (s == null) return "";
        s = P_TAG.matcher(s).replaceAll(" ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'");
        s = s.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s{2,}", " ").trim();
        while (s.endsWith("/") || s.endsWith(" /")) {
            s = s.endsWith(" /") ? s.substring(0, s.length() - 2) : s.substring(0, s.length() - 1);
            s = s.trim();
        }
        return s;
    }

    /* ==================== 列表解析 ==================== */

    private JSONArray parseCards(String html) {
        JSONArray out = new JSONArray();
        if (html == null || html.isEmpty()) return out;
        Matcher m = P_CARD.matcher(html);
        List<Integer> ends = new ArrayList<>();
        List<String> slugs = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (m.find()) {
            ends.add(m.end());
            slugs.add(m.group(1));
            names.add(m.group(2));
        }
        java.util.HashSet<String> done = new java.util.HashSet<>();
        for (int i = 0; i < slugs.size(); i++) {
            if (!done.add(slugs.get(i))) continue;
            int start = ends.get(i);
            int end = (i + 1 < ends.size()) ? ends.get(i + 1) : Math.min(html.length(), start + 800);
            String block = html.substring(start, Math.max(start, end));
            JSONObject o = new JSONObject();
            try {
                o.put("vod_id", slugs.get(i));
                o.put("vod_name", strip(names.get(i)));
                Matcher im = P_IMG.matcher(block);
                String img = "";
                while (im.find()) {
                    String cand = im.group(1);
                    if (cand.startsWith("http") && !cand.contains("load.gif")) {
                        img = cand;
                        break;
                    }
                }
                o.put("vod_pic", pic(img));
                Matcher nm = P_NOTE.matcher(block);
                o.put("vod_remarks", nm.find() ? strip(nm.group(1)) : "");
            } catch (Throwable ignored) {
            }
            out.put(o);
        }
        return out;
    }

    private int pageCount(String html, int page) {
        if (html == null) return page;
        Matcher nm = P_NUM.matcher(html);
        if (nm.find()) {
            try {
                return Math.max(page, Integer.parseInt(nm.group(2)));
            } catch (Throwable ignored) {
            }
        }
        Matcher lm = P_LAST.matcher(html);
        if (lm.find()) {
            try {
                return Math.max(page, Integer.parseInt(lm.group(1)));
            } catch (Throwable ignored) {
            }
        }
        return page;
    }

    private JSONObject ajaxData(int page) {
        String text = fetch(base + "/index.php/ajax/data?mid=1&limit=10&page=" + page);
        if (text == null) return null;
        String t = text.trim();
        if (!t.startsWith("{")) return null;
        try {
            return new JSONObject(t);
        } catch (Throwable e) {
            return null;
        }
    }

    private void appendList(JSONArray dst, JSONObject payload, java.util.HashSet<String> seen) {
        if (payload == null) return;
        JSONArray list = payload.optJSONArray("list");
        if (list == null) return;
        for (int i = 0; i < list.length(); i++) {
            JSONObject src = list.optJSONObject(i);
            if (src == null) continue;
            String slug = src.optString("vod_en", "");
            if (slug.isEmpty() || "null".equals(slug)) continue;
            if (!seen.add(slug)) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("vod_id", slug);
                o.put("vod_name", src.optString("vod_name", ""));
                o.put("vod_pic", pic(src.optString("vod_pic", "")));
                o.put("vod_remarks", src.optString("vod_remarks", ""));
                String tn = src.optString("type_name", "");
                if (!tn.isEmpty() && !"null".equals(tn)) o.put("type_name", tn);
                dst.put(o);
            } catch (Throwable ignored) {
            }
        }
    }

    /* ==================== spider api ==================== */

    @Override
    public String homeContent(boolean filter) {
        JSONObject out = new JSONObject();
        try {
            String home = fetch(base + "/");
            JSONArray classes = new JSONArray();
            Matcher m = P_CLASS.matcher(home);
            Map<String, String> seen = new LinkedHashMap<>();
            while (m.find()) {
                String id = m.group(1), name = strip(m.group(2));
                if (name.isEmpty() || "null".equals(name) || seen.containsKey(id)) continue;
                if (name.contains("资讯") || name.contains("专题")) continue;
                seen.put(id, name);
            }
            for (Map.Entry<String, String> e : seen.entrySet()) {
                JSONObject c = new JSONObject();
                c.put("type_id", e.getKey());
                c.put("type_name", e.getValue());
                classes.put(c);
            }
            out.put("class", classes);

            JSONArray list = new JSONArray();
            java.util.HashSet<String> seenId = new java.util.HashSet<>();
            for (int p = 1; p <= 2; p++) appendList(list, ajaxData(p), seenId);
            out.put("list", list);
            out.put("filters", new JSONObject());
        } catch (Throwable e) {
            SpiderDebug.log("Vdm5 home err " + e);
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
            String html = fetch(base + "/show_" + tid + "--------" + page + "---.html");
            JSONArray list = parseCards(html);
            int pc = pageCount(html, page);
            if (list.length() == 0 && page > 1) pc = page;
            out.put("page", page);
            out.put("pagecount", pc);
            out.put("limit", list.length());
            out.put("total", pc * Math.max(1, list.length()));
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("Vdm5 category err " + e);
        }
        return out.toString();
    }

    @Override
    public String detailContent(List<String> ids) {
        JSONObject out = new JSONObject();
        try {
            if (ids == null || ids.isEmpty()) {
                out.put("list", new JSONArray());
                return out.toString();
            }
            String slug = ids.get(0).trim();
            String html = fetch(base + "/vodetail_" + slug + ".html");
            JSONObject v = new JSONObject();
            v.put("vod_id", slug);

            Matcher h1 = P_H1.matcher(html);
            v.put("vod_name", h1.find() ? strip(h1.group(1)) : "");

            String picUrl = "";
            Matcher im = P_IMG.matcher(html);
            int guard = 0;
            while (im.find() && guard++ < 400) {
                String cand = im.group(1);
                if (cand.startsWith("http") && !cand.contains("load.gif")) {
                    picUrl = cand;
                    break;
                }
            }
            v.put("vod_pic", pic(picUrl));

            Matcher intro = P_INTRO.matcher(html);
            v.put("vod_content", intro.find() ? strip(intro.group(1)) : "");

            Matcher pb = P_PBLOCK.matcher(html);
            while (pb.find()) {
                String block = pb.group(1);
                Matcher lm = P_LABEL.matcher(block);
                List<int[]> marks = new ArrayList<>();
                List<String> keys = new ArrayList<>();
                while (lm.find()) {
                    marks.add(new int[]{lm.start(), lm.end()});
                    keys.add(strip(lm.group(1)));
                }
                for (int i = 0; i < keys.size(); i++) {
                    int s0 = marks.get(i)[1];
                    int e0 = (i + 1 < marks.size()) ? marks.get(i + 1)[0] : block.length();
                    String k = keys.get(i);
                    String val = strip(block.substring(s0, Math.max(s0, e0)));
                    if (val.isEmpty()) continue;
                    if (k.startsWith("主演") || k.startsWith("演员")) v.put("vod_actor", val);
                    else if (k.startsWith("导演")) v.put("vod_director", val);
                    else if (k.startsWith("地区")) v.put("vod_area", val);
                    else if (k.startsWith("年份") || k.startsWith("年代")) v.put("vod_year", val);
                    else if (k.startsWith("语言")) v.put("vod_lang", val);
                    else if (k.startsWith("类型")) v.put("type_name", val);
                    else if (k.startsWith("更新") || k.startsWith("备注")) v.put("vod_remarks", val);
                }
            }

            StringBuilder from = new StringBuilder();
            StringBuilder url = new StringBuilder();
            Matcher lm = P_LINE.matcher(html);
            int idx = 1;
            while (lm.find()) {
                String block = lm.group(1);
                Matcher nm = P_LINE_NAME.matcher(block);
                String lineName = nm.find() ? strip(nm.group(1)) : ("线路" + idx);
                if (lineName.isEmpty()) lineName = "线路" + idx;
                StringBuilder eps = new StringBuilder();
                Matcher em = P_EP.matcher(block);
                java.util.HashSet<String> had = new java.util.HashSet<>();
                while (em.find()) {
                    String href = em.group(1);
                    if (!href.contains("/dmplay_")) continue;
                    String nmEp = strip(em.group(2));
                    if (nmEp.isEmpty()) continue;
                    if (!had.add(href)) continue;
                    if (eps.length() > 0) eps.append("#");
                    eps.append(nmEp).append("$").append(href);
                }
                if (eps.length() == 0) {
                    idx++;
                    continue;
                }
                if (from.length() > 0) {
                    from.append("$$$");
                    url.append("$$$");
                }
                from.append(lineName);
                url.append(eps);
                idx++;
            }
            v.put("vod_play_from", from.toString());
            v.put("vod_play_url", url.toString());

            JSONArray list = new JSONArray();
            list.put(v);
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("Vdm5 detail err " + e);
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
            String wd = URLEncoder.encode(key == null ? "" : key, "UTF-8");
            JSONArray list = new JSONArray();
            String text = fetch(base + "/index.php/ajax/suggest?mid=1&wd=" + wd + "&limit=50");
            if (text != null && text.trim().startsWith("{")) {
                try {
                    JSONObject d = new JSONObject(text.trim());
                    JSONArray arr = d.optJSONArray("list");
                    if (arr != null) {
                        java.util.HashSet<String> seen = new java.util.HashSet<>();
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject src = arr.optJSONObject(i);
                            if (src == null) continue;
                            String slug = src.optString("en", "");
                            if (slug.isEmpty() || "null".equals(slug) || !seen.add(slug)) continue;
                            JSONObject o = new JSONObject();
                            o.put("vod_id", slug);
                            o.put("vod_name", src.optString("name", ""));
                            o.put("vod_pic", pic(src.optString("pic", "")));
                            o.put("vod_remarks", "");
                            list.put(o);
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (list.length() == 0) {
                list = parseCards(fetch(base + "/search_-------------.html?wd=" + wd));
            }
            out.put("page", 1);
            out.put("pagecount", 1);
            out.put("limit", list.length());
            out.put("total", list.length());
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("Vdm5 search err " + e);
        }
        return out.toString();
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        JSONObject out = new JSONObject();
        try {
            String href = id == null ? "" : id.trim();
            if (href.startsWith("/")) href = base + href;
            String real = "";
            if (href.contains(".m3u8") || href.contains(".mp4")) {
                real = href;
            } else {
                real = parsePlayerUrl(fetch(href));
            }
            if (real.isEmpty()) {
                out.put("parse", 1);
                out.put("url", href);
            } else {
                out.put("parse", 0);
                out.put("url", real);
            }
            out.put("flag", flag == null ? "" : flag);
            out.put("header", "");
        } catch (Throwable e) {
            SpiderDebug.log("Vdm5 play err " + e);
        }
        return out.toString();
    }

    /** 从播放页 HTML 里抠 player_aaaa 的 url（encrypt=0） */
    private String parsePlayerUrl(String html) {
        if (html == null || html.isEmpty()) return "";
        int i = html.indexOf("player_aaaa=");
        if (i < 0) {
            Matcher m = Pattern.compile("https?://[^\"'\\s\\\\]+\\.(?:m3u8|mp4)[^\"'\\s\\\\]*").matcher(html);
            return m.find() ? m.group() : "";
        }
        int start = html.indexOf('{', i);
        if (start < 0) return "";
        int depth = 0;
        boolean inStr = false, escape = false;
        int end = -1;
        for (int p = start; p < html.length(); p++) {
            char c = html.charAt(p);
            if (inStr) {
                if (escape) escape = false;
                else if (c == '\\') escape = true;
                else if (c == '"') inStr = false;
                continue;
            }
            if (c == '"') inStr = true;
            else if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) {
                    end = p + 1;
                    break;
                }
            }
        }
        if (end < 0) return "";
        String json = html.substring(start, end).replace("\\/", "/");
        try {
            JSONObject o = new JSONObject(json);
            String url = o.optString("url", "");
            if (url != null && (url.startsWith("http") || url.startsWith("//"))) {
                return url.startsWith("//") ? "https:" + url : url;
            }
        } catch (Throwable e) {
            SpiderDebug.log("Vdm5 player json err " + e);
        }
        return "";
    }
}
