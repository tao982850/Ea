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
 * mxone 主题动漫站爬虫（叽哔 jibi.cc / 番茄 fqdm.cc 同一套模板）。
 *
 * 站点特征：
 *  - 分类导航：/index.php/vod/type/id/{tid}.html
 *  - 分类列表页：同上，卡片 class="module-poster-item module-item"（无分页，单页 42 条）
 *  - 全站最新：/index.php/ajax/data?mid=1&limit=N&page=P（tid 参数被站点忽略，只能当"最新"用）
 *  - 详情：/index.php/vod/detail/id/{id}.html（线路 tab + module-play-list-link 选集）
 *  - 播放：播放页里 player_aaaa 的 encrypt=0 直接给 m3u8
 *  - 搜索：/index.php/vod/search.html?wd=
 */
public class MxOne extends Spider {

    private static final String UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final Pattern P_URL = Pattern.compile("https?://[^\"'\\s,}]+");

    private static final Pattern P_CLASS = Pattern.compile("<a href=\"/index\\.php/vod/type/id/(\\d+)\\.html\"[^>]*title=\"([^\"]*)\"");
    private static final Pattern P_CARD = Pattern.compile("<a href=\"/index\\.php/vod/detail/id/(\\d+)\\.html\" title=\"([^\"]*)\" class=\"module-poster-item[^\"]*\"");
    private static final Pattern P_CARD2 = Pattern.compile("<a href=\"/index\\.php/vod/detail/id/(\\d+)\\.html\" class=\"module-card-item-poster\"");
    private static final Pattern P_IMG = Pattern.compile("(?:data-original|data-src|src)=\"([^\"]+)\"");
    private static final Pattern P_NOTE = Pattern.compile("module-item-note\">([^<]*)<");
    private static final Pattern P_ALT = Pattern.compile("alt=\"([^\"]*)\"");
    private static final Pattern P_H1 = Pattern.compile("<h1[^>]*>([^<]+)</h1>");
    private static final Pattern P_TAB = Pattern.compile("<div class=\"module-tab-item tab-item\" data-dropdown-value=\"([^\"]+)\"");
    private static final Pattern P_PLAY_LINK = Pattern.compile("<a class=\"module-play-list-link\" href=\"([^\"]+)\"[^>]*>(?:<span>([^<]*)</span>)?");
    private static final Pattern P_SID = Pattern.compile("/sid/(\\d+)/nid/");
    private static final Pattern P_INFO = Pattern.compile("<span class=\"module-info-item-title\">([^<：:]{1,6})[：:]?</span>\\s*<div class=\"module-info-item-content\">(.*?)</div>", Pattern.DOTALL);
    private static final Pattern P_INTRO = Pattern.compile("module-info-introduction-content[^>]*>(.*?)</div>", Pattern.DOTALL);
    private static final Pattern P_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern P_DIGIT = Pattern.compile("(\\d+)");

    private String base = "https://www.jibi.cc";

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
            if (code >= 400) SpiderDebug.log("MxOne http " + code + " " + url);
            return text;
        } catch (Throwable e) {
            SpiderDebug.log("MxOne fetch fail " + url + " : " + e);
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
        if (p.isEmpty() || "null".equals(p)) return "";
        if (p.startsWith("//")) return "https:" + p;
        if (p.startsWith("http")) return p;
        if (p.startsWith("./")) p = p.substring(2);
        if (p.startsWith("/")) return base + p;
        return base + "/" + p;
    }

    private static String strip(String s) {
        if (s == null) return "";
        s = P_TAG.matcher(s).replaceAll(" ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'");
        s = s.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s{2,}", " ").trim();
        // 站点在导演/演员后面带一个 <span class="slash">/</span>，去掉尾部的 " /" 与 "/ "
        while (s.endsWith("/") || s.endsWith(" /") || s.endsWith("/ ") || s.endsWith("|") || s.endsWith(" |")) {
            if (s.endsWith(" /")) s = s.substring(0, s.length() - 2);
            else if (s.endsWith("/ ")) s = s.substring(0, s.length() - 2);
            else s = s.substring(0, s.length() - 1);
            s = s.trim();
        }
        return s;
    }

    private static String abs(String href) {
        if (href == null) return "";
        if (href.startsWith("http")) return href;
        return href;
    }

    /* ==================== 列表解析 ==================== */

    /** 分类页（module-poster-item） */
    private JSONArray parseCards(String html) {
        JSONArray out = new JSONArray();
        if (html == null || html.isEmpty()) return out;
        Matcher m = P_CARD.matcher(html);
        List<int[]> pos = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (m.find()) {
            pos.add(new int[]{m.start(), m.end()});
            ids.add(m.group(1));
            names.add(m.group(2));
        }
        java.util.HashSet<String> done = new java.util.HashSet<>();
        for (int i = 0; i < ids.size(); i++) {
            if (!done.add(ids.get(i))) continue;
            int end = (i + 1 < pos.size()) ? pos.get(i + 1)[0] : Math.min(html.length(), pos.get(i)[1] + 1600);
            String block = html.substring(pos.get(i)[1], Math.max(pos.get(i)[1], end));
            JSONObject o = new JSONObject();
            try {
                o.put("vod_id", ids.get(i));
                o.put("vod_name", names.get(i));
                Matcher im = P_IMG.matcher(block);
                String img = "";
                while (im.find()) {
                    String cand = im.group(1);
                    if (cand.startsWith("http") && !cand.contains("load.gif") && !cand.contains("errorpic")) {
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

    /** 搜索页（module-card-item） */
    private JSONArray parseSearchCards(String html) {
        JSONArray out = new JSONArray();
        if (html == null || html.isEmpty()) return out;
        Matcher m = P_CARD2.matcher(html);
        List<Integer> ends = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        while (m.find()) {
            ends.add(m.end());
            ids.add(m.group(1));
        }
        java.util.HashSet<String> done = new java.util.HashSet<>();
        for (int i = 0; i < ids.size(); i++) {
            if (!done.add(ids.get(i))) continue;
            int start = ends.get(i);
            int end = (i + 1 < ends.size()) ? ends.get(i + 1) : Math.min(html.length(), start + 2000);
            String block = html.substring(start, Math.max(start, end));
            JSONObject o = new JSONObject();
            try {
                o.put("vod_id", ids.get(i));
                Matcher am = P_ALT.matcher(block);
                o.put("vod_name", am.find() ? strip(am.group(1)) : "");
                Matcher im = P_IMG.matcher(block);
                String img = "";
                while (im.find()) {
                    String cand = im.group(1);
                    if (cand.startsWith("http") && !cand.contains("load.gif") && !cand.contains("errorpic")) {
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

    /** ajax/data 全站最新 */
    private JSONObject ajaxData(String query) {
        String text = fetch(base + "/index.php/ajax/data?" + query);
        if (text == null || text.trim().isEmpty()) return null;
        try {
            return new JSONObject(text);
        } catch (Throwable e) {
            SpiderDebug.log("MxOne ajax json fail " + e);
            return null;
        }
    }

    private JSONArray ajaxList(JSONObject d) {
        JSONArray out = new JSONArray();
        if (d == null) return out;
        JSONArray list = d.optJSONArray("list");
        if (list == null) return out;
        for (int i = 0; i < list.length(); i++) {
            JSONObject src = list.optJSONObject(i);
            if (src == null) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("vod_id", src.optString("vod_id", ""));
                o.put("vod_name", src.optString("vod_name", ""));
                o.put("vod_pic", pic(src.optString("vod_pic", "")));
                o.put("vod_remarks", src.optString("vod_remarks", ""));
                String tn = src.optString("type_name", "");
                if (!tn.isEmpty() && !"null".equals(tn)) o.put("type_name", tn);
                out.put(o);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /* ==================== spider api ==================== */

    @Override
    public String homeContent(boolean filter) {
        JSONObject out = new JSONObject();
        try {
            String home = fetch(base + "/");
            JSONArray classes = new JSONArray();
            if (home != null && !home.isEmpty()) {
                Matcher m = P_CLASS.matcher(home);
                Map<String, String> seen = new LinkedHashMap<>();
                while (m.find()) {
                    String id = m.group(1), name = strip(m.group(2));
                    if (name.isEmpty() || seen.containsKey(id)) continue;
                    seen.put(id, name);
                }
                for (Map.Entry<String, String> e : seen.entrySet()) {
                    JSONObject c = new JSONObject();
                    c.put("type_id", e.getKey());
                    c.put("type_name", e.getValue());
                    classes.put(c);
                }
            }
            if (classes.length() == 0) {
                String[][] def = {{"1", "日韩动漫"}, {"2", "国产动漫"}, {"3", "港台动漫"}, {"4", "欧美动漫"}, {"5", "动漫综合"}};
                for (String[] d : def) {
                    JSONObject c = new JSONObject();
                    c.put("type_id", d[0]);
                    c.put("type_name", d[1]);
                    classes.put(c);
                }
            }
            out.put("class", classes);
            // 首页推荐：全站最新。站点把 limit 写死成 10，取两页凑 20 条
            JSONArray home2 = new JSONArray();
            java.util.HashSet<String> seenId = new java.util.HashSet<>();
            for (int p = 1; p <= 2; p++) {
                JSONArray one = ajaxList(ajaxData("mid=1&limit=10&page=" + p));
                for (int i = 0; i < one.length(); i++) {
                    JSONObject o = one.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("vod_id");
                    if (id.isEmpty() || !seenId.add(id)) continue;
                    home2.put(o);
                }
            }
            out.put("list", home2);
            out.put("filters", new JSONObject());
        } catch (Throwable e) {
            SpiderDebug.log("MxOne home err " + e);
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
            JSONArray list;
            int pagecount;
            if (page <= 1) {
                // 分类页只有第一页（站点去掉了分页链接）
                list = parseCards(fetch(base + "/index.php/vod/type/id/" + tid + ".html"));
                pagecount = 1;
            } else {
                // 第 2 页起退回全站最新流，保证能一直往后翻
                JSONObject d = ajaxData("mid=1&limit=20&page=" + page);
                list = ajaxList(d);
                pagecount = d == null ? page : Math.max(page, d.optInt("pagecount", page));
            }
            out.put("page", page);
            out.put("pagecount", pagecount);
            out.put("limit", list.length());
            out.put("total", pagecount * 20);
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("MxOne category err " + e);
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
            String id = ids.get(0).trim();
            String html = fetch(base + "/index.php/vod/detail/id/" + id + ".html");
            JSONObject v = new JSONObject();
            v.put("vod_id", id);

            Matcher h1 = P_H1.matcher(html);
            v.put("vod_name", h1.find() ? strip(h1.group(1)) : "");

            // 封面
            String picUrl = "";
            Matcher im = P_IMG.matcher(html);
            int guard = 0;
            while (im.find() && guard++ < 400) {
                String cand = im.group(1);
                if (cand.startsWith("http") && !cand.contains("load.gif") && !cand.contains("errorpic")) {
                    picUrl = cand;
                    break;
                }
            }
            v.put("vod_pic", pic(picUrl));

            // 简介
            Matcher intro = P_INTRO.matcher(html);
            v.put("vod_content", intro.find() ? strip(intro.group(1)) : "");

            // 导演/演员/地区/年份/语言/类型
            Matcher inf = P_INFO.matcher(html);
            while (inf.find()) {
                String k = strip(inf.group(1));
                String val = strip(inf.group(2));
                if (val.isEmpty()) continue;
                if (k.startsWith("导演")) v.put("vod_director", val);
                else if (k.startsWith("演员")) v.put("vod_actor", val);
                else if (k.startsWith("地区")) v.put("vod_area", val);
                else if (k.startsWith("年份")) v.put("vod_year", val);
                else if (k.startsWith("语言")) v.put("vod_lang", val);
                else if (k.startsWith("类型") || k.startsWith("分类")) v.put("type_name", val);
            }

            // 线路 + 选集：按 sid 分组
            LinkedHashMap<String, List<String>> bySid = new LinkedHashMap<>();
            Matcher pl = P_PLAY_LINK.matcher(html);
            while (pl.find()) {
                String href = pl.group(1);
                String epName = pl.group(2) == null ? "" : strip(pl.group(2));
                Matcher sm = P_SID.matcher(href);
                if (!sm.find()) continue;
                String sid = sm.group(1);
                String url = abs(href);
                if (epName.isEmpty()) epName = "第" + url.replaceAll(".*/nid/(\\d+)\\.html.*", "$1") + "集";
                List<String> eps = bySid.get(sid);
                if (eps == null) {
                    eps = new ArrayList<>();
                    bySid.put(sid, eps);
                }
                if (!eps.contains(epName + "$" + url)) eps.add(epName + "$" + url);
            }

            // 线路名：优先用 tab 名（tab 名里的数字能与 sid 一一对应时）
            List<String> tabs = new ArrayList<>();
            Matcher tm = P_TAB.matcher(html);
            while (tm.find()) tabs.add(strip(tm.group(1)));

            LinkedHashMap<String, String> sidName = new LinkedHashMap<>();
            List<String> sids = new ArrayList<>(bySid.keySet());
            boolean tabMappable = tabs.size() == sids.size();
            if (tabMappable) {
                Map<String, String> numToTab = new HashMap<>();
                for (String t : tabs) {
                    Matcher dm = P_DIGIT.matcher(t);
                    String last = null;
                    while (dm.find()) last = dm.group(1);
                    if (last == null || numToTab.containsKey(last)) {
                        tabMappable = false;
                        break;
                    }
                    numToTab.put(last, t);
                }
                if (tabMappable) {
                    for (String sid : sids) {
                        String nm = numToTab.get(sid);
                        if (nm == null) {
                            tabMappable = false;
                            break;
                        }
                        sidName.put(sid, nm);
                    }
                }
            }
            if (!tabMappable) {
                int idx = 1;
                for (String sid : sids) sidName.put(sid, "线路" + (idx++));
            }

            StringBuilder from = new StringBuilder();
            StringBuilder url = new StringBuilder();
            for (String sid : sids) {
                List<String> eps = bySid.get(sid);
                if (eps == null || eps.isEmpty()) continue;
                if (from.length() > 0) {
                    from.append("$$$");
                    url.append("$$$");
                }
                from.append(sidName.get(sid));
                StringBuilder one = new StringBuilder();
                for (String e : eps) {
                    if (one.length() > 0) one.append("#");
                    one.append(e);
                }
                url.append(one);
            }
            v.put("vod_play_from", from.toString());
            v.put("vod_play_url", url.toString());

            JSONArray list = new JSONArray();
            list.put(v);
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("MxOne detail err " + e);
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
            String url = base + "/index.php/vod/search.html?wd=" + wd;
            int page = 1;
            try {
                page = Integer.parseInt(pg);
            } catch (Throwable ignored) {
            }
            if (page > 1) url = base + "/index.php/vod/search/wd/" + wd + "/page/" + page + ".html";
            JSONArray list = parseSearchCards(fetch(url));
            out.put("page", page);
            out.put("pagecount", list.length() >= 20 ? page + 1 : page);
            out.put("limit", list.length());
            out.put("total", list.length());
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("MxOne search err " + e);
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
                String html = fetch(href);
                real = parsePlayerUrl(html);
            }
            out.put("parse", 0);
            out.put("flag", flag == null ? "" : flag);
            out.put("url", real);
            out.put("header", "");
            if (real.isEmpty()) SpiderDebug.log("MxOne play empty : " + href);
        } catch (Throwable e) {
            SpiderDebug.log("MxOne play err " + e);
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
            if (url != null && url.startsWith("http")) return url;
        } catch (Throwable e) {
            SpiderDebug.log("MxOne player json err " + e);
        }
        return "";
    }
}
