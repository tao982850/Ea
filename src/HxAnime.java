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
 * 海星动漫 haixingdmx.com 爬虫（自研 CMS，非苹果CMS）。
 *
 * 站点特征：
 *  - 列表 /list/?region=日本&pagesize=24&pageindex=N（pageindex 从 0 开始，尾页链接里带总页数）
 *  - 详情 /view/{aid}.html，六条播放线路（menu0 的 播放Ⅰ…Ⅵ），选集链接 /play/{aid}-{line}-{ep}.html（ep 从 0 开始）
 *  - 搜索 /s_all?ex=1&kw=
 *  - 播放：页面里的 setPlayFrm 会请求 /playinfo?aid=&playindex=&epindex=&r=<随机>，
 *    返回的是 16 进制密文（或 ipchk 提示），需要：
 *      - 先访问播放页拿到 t1/k1 会话 cookie；
 *      - 被判定未验证时写 k2/t2（k2 = 当前毫秒 - 285349393140，t2 = 当前毫秒）再重试；
 *      - 密文按下面的 decode() 还原成 JSON：{"purl":"...","vurl":"<m3u8>","inv":"0"}
 *    解密算法（来自 pck.js 反混淆）：逐字节
 *      v = ((b + 0x100000 - 0x943) - ((len/2 - 1) - (i/2))) & 0xFF，结果按字节倒序拼接。
 */
public class HxAnime extends Spider {

    private static final String UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
    private static final Pattern P_URL = Pattern.compile("https?://[^\"'\\s,}]+");
    private static final long COOKIE_OFFSET = 285349393140L;

    private static final Pattern P_CARD = Pattern.compile("<a href=\"/view/([0-9a-zA-Z]+)\\.html\">\\s*<img[^>]*?src=\"([^\"]+)\"[^>]*?alt=\"([^\"]*)\"");
    private static final Pattern P_REMARK = Pattern.compile("<font color=\"red\">([^<]*)</font>");
    private static final Pattern P_H1 = Pattern.compile("<h1>([^<]+)</h1>");
    private static final Pattern P_PIC = Pattern.compile("<img[^>]+src=\"(https?://[^\"]+/pic/[^\"]+)\"");
    private static final Pattern P_INFO = Pattern.compile("<div class=\"info\">(.*?)</div>", Pattern.DOTALL);
    private static final Pattern P_LABEL = Pattern.compile("<label>([^<]{1,6}):?</label>([\\s\\S]{0,240}?)</(?:p|span)>");
    private static final Pattern P_TAB = Pattern.compile("<li onClick=\"setTab\\(0,(\\d+)\\)\"[^>]*>([^<]+)</li>");
    private static final Pattern P_PLAY = Pattern.compile("<a href=\"(/play/([0-9a-zA-Z]+)-(\\d+)-(\\d+)\\.html)\"[^>]*>([^<]+)</a>");
    private static final Pattern P_MOVURL = Pattern.compile("<div class=\"movurl\"[^>]*>([\\s\\S]*?)</div>");
    private static final Pattern P_LASTPAGE = Pattern.compile("pageindex=(\\d+)\"[^>]*>\\s*尾页");
    private static final Pattern P_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern P_PLAYID = Pattern.compile("/play/([0-9a-zA-Z]+)-(\\d+)-(\\d+)\\.html");

    private String base = "https://www.haixingdmx.com";
    private final Map<String, String> cookies = new LinkedHashMap<>();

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
        return fetch(url, false);
    }

    private String fetch(String url, boolean keepCookie) {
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
            String ck = cookieHeader();
            if (!ck.isEmpty()) conn.setRequestProperty("Cookie", ck);
            int code = conn.getResponseCode();
            if (keepCookie) readCookies(conn);
            InputStream in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) return "";
            String text = new String(readAll(in), "UTF-8");
            if (code >= 400) SpiderDebug.log("HxAnime http " + code + " " + url);
            return text;
        } catch (Throwable e) {
            SpiderDebug.log("HxAnime fetch fail " + url + " : " + e);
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

    private void readCookies(HttpURLConnection conn) {
        try {
            Map<String, List<String>> hs = conn.getHeaderFields();
            for (Map.Entry<String, List<String>> e : hs.entrySet()) {
                if (e.getKey() == null || !"set-cookie".equalsIgnoreCase(e.getKey())) continue;
                for (String v : e.getValue()) {
                    if (v == null) continue;
                    int eq = v.indexOf('=');
                    if (eq <= 0) continue;
                    String name = v.substring(0, eq).trim();
                    String val = v.substring(eq + 1);
                    int semi = val.indexOf(';');
                    if (semi >= 0) val = val.substring(0, semi);
                    cookies.put(name, val.trim());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private String cookieHeader() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : cookies.entrySet()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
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

    private String abs(String href) {
        if (href == null) return "";
        if (href.startsWith("//")) href = "https:" + href;
        else if (!href.startsWith("http")) href = href.startsWith("/") ? base + href : base + "/" + href;
        return picFix(href);
    }

    /**
     * 站点图床 img.haixingdmx.com 对「无 Referer 且 URL 以 .webp/.jpg 结尾」的请求直接 403，
     * 随便带个 query（?v=1）就能绕过，海报墙才不会退化成「彩色块 + 首字」。
     */
    private static String picFix(String url) {
        if (url == null) return "";
        if (url.contains("img.haixingdmx.com") && !url.contains("?")) return url + "?v=1";
        return url;
    }

    private static String strip(String s) {
        if (s == null) return "";
        s = P_TAG.matcher(s).replaceAll(" ");
        s = s.replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&#39;", "'");
        s = s.replaceAll("[\\r\\n\\t]+", " ").replaceAll("\\s{2,}", " ").trim();
        return s;
    }

    private JSONArray parseCards(String html) {
        JSONArray out = new JSONArray();
        if (html == null || html.isEmpty()) return out;
        Matcher m = P_CARD.matcher(html);
        List<Integer> ends = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        List<String> pics = new ArrayList<>();
        List<String> names = new ArrayList<>();
        while (m.find()) {
            ends.add(m.end());
            ids.add(m.group(1));
            pics.add(m.group(2));
            names.add(m.group(3));
        }
        java.util.HashSet<String> done = new java.util.HashSet<>();
        for (int i = 0; i < ids.size(); i++) {
            if (!done.add(ids.get(i))) continue;
            int start = ends.get(i);
            int end = (i + 1 < ends.size()) ? ends.get(i + 1) : Math.min(html.length(), start + 900);
            String block = html.substring(start, Math.max(start, end));
            JSONObject o = new JSONObject();
            try {
                o.put("vod_id", ids.get(i));
                o.put("vod_name", strip(names.get(i)));
                o.put("vod_pic", abs(pics.get(i)));
                Matcher rm = P_REMARK.matcher(block);
                o.put("vod_remarks", rm.find() ? strip(rm.group(1)) : "");
            } catch (Throwable ignored) {
            }
            out.put(o);
        }
        return out;
    }

    private static String queryOf(String tid) {
        if (tid == null) return "";
        if ("jp".equals(tid)) return "region=" + enc("日本");
        if ("cn".equals(tid)) return "region=" + enc("中国");
        if ("us".equals(tid)) return "region=" + enc("美国");
        if ("movie".equals(tid)) return "genre=" + enc("剧场版");
        if ("ova".equals(tid)) return "genre=OVA";
        if ("end".equals(tid)) return "status=" + enc("完结");
        if ("air".equals(tid)) return "status=" + enc("连载");
        return "";
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Throwable e) {
            return s;
        }
    }

    /* ==================== spider api ==================== */

    @Override
    public String homeContent(boolean filter) {
        JSONObject out = new JSONObject();
        try {
            JSONArray classes = new JSONArray();
            String[][] def = {{"", "全部动漫"}, {"jp", "日本动漫"}, {"cn", "国产动漫"},
                    {"movie", "剧场版"}, {"ova", "OVA版"}, {"air", "连载中"}, {"end", "已完结"}};
            for (String[] d : def) {
                JSONObject c = new JSONObject();
                c.put("type_id", d[0]);
                c.put("type_name", d[1]);
                classes.put(c);
            }
            out.put("class", classes);
            out.put("filters", new JSONObject());
            JSONArray list = parseCards(fetch(base + "/list/?pagesize=24&pageindex=0"));
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("HxAnime home err " + e);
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
            String q = queryOf(tid);
            StringBuilder sb = new StringBuilder(base).append("/list/?");
            if (!q.isEmpty()) sb.append(q).append('&');
            sb.append("pagesize=24&pageindex=").append(Math.max(0, page - 1));
            String html = fetch(sb.toString());
            JSONArray list = parseCards(html);
            int pc = page;
            Matcher lm = P_LASTPAGE.matcher(html);
            if (lm.find()) {
                try {
                    pc = Math.max(page, Integer.parseInt(lm.group(1)) + 1);
                } catch (Throwable ignored) {
                }
            }
            out.put("page", page);
            out.put("pagecount", pc);
            out.put("limit", list.length());
            out.put("total", pc * Math.max(1, list.length()));
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("HxAnime category err " + e);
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
            String aid = ids.get(0).trim();
            String html = fetch(base + "/view/" + aid + ".html");
            JSONObject v = new JSONObject();
            v.put("vod_id", aid);

            Matcher h1 = P_H1.matcher(html);
            v.put("vod_name", h1.find() ? strip(h1.group(1)) : "");
            Matcher pm = P_PIC.matcher(html);
            v.put("vod_pic", pm.find() ? abs(pm.group(1)) : "");
            Matcher im = P_INFO.matcher(html);
            v.put("vod_content", im.find() ? strip(im.group(1)) : "");

            Matcher lb = P_LABEL.matcher(html);
            while (lb.find()) {
                String k = strip(lb.group(1));
                String val = strip(lb.group(2));
                if (val.isEmpty()) continue;
                if (k.startsWith("别名")) v.put("vod_sub", val);
                else if (k.startsWith("地区")) v.put("vod_area", val);
                else if (k.startsWith("类型")) v.put("type_name", val);
                else if (k.startsWith("上映") || k.startsWith("年份")) {
                    if (val.length() >= 4) v.put("vod_year", val.substring(0, 4));
                } else if (k.startsWith("声优") || k.startsWith("演员") || k.startsWith("主演")) {
                    v.put("vod_actor", val);
                } else if (k.startsWith("导演") || k.startsWith("制作")) {
                    v.put("vod_director", val);
                }
            }

            // 线路名：menu0 的 tab 文本
            List<String> names = new ArrayList<>();
            Matcher tm = P_TAB.matcher(html);
            while (tm.find()) {
                String n = strip(tm.group(2));
                if (!n.isEmpty()) names.add(n);
            }

            // 选集：按 movurl 块顺序对应线路
            List<List<String[]>> lines = new ArrayList<>();
            Matcher mm = P_MOVURL.matcher(html);
            while (mm.find()) {
                List<String[]> eps = new ArrayList<>();
                Matcher em = P_PLAY.matcher(mm.group(1));
                java.util.HashSet<String> had = new java.util.HashSet<>();
                while (em.find()) {
                    String path = em.group(1);
                    if (path.contains("/" + aid + "-")) {
                        if (!had.add(path)) continue;
                        eps.add(new String[]{strip(em.group(5)), path});
                    }
                }
                if (!eps.isEmpty()) lines.add(eps);
            }

            StringBuilder from = new StringBuilder();
            StringBuilder url = new StringBuilder();
            for (int i = 0; i < lines.size(); i++) {
                String nm = (i < names.size() && !names.get(i).isEmpty()) ? names.get(i) : ("线路" + (i + 1));
                if (from.length() > 0) {
                    from.append("$$$");
                    url.append("$$$");
                }
                from.append(nm);
                StringBuilder one = new StringBuilder();
                for (String[] e : lines.get(i)) {
                    if (one.length() > 0) one.append("#");
                    one.append(e[0]).append("$").append(e[1]);
                }
                url.append(one);
            }
            v.put("vod_play_from", from.toString());
            v.put("vod_play_url", url.toString());

            JSONArray list = new JSONArray();
            list.put(v);
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("HxAnime detail err " + e);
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
            String kw = key == null ? "" : key.trim();
            JSONArray list = parseCards(fetch(base + "/s_all?ex=1&kw=" + enc(kw)));
            out.put("page", 1);
            out.put("pagecount", 1);
            out.put("limit", list.length());
            out.put("total", list.length());
            out.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("HxAnime search err " + e);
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
            Matcher pm = P_PLAYID.matcher(href);
            if (pm.find()) {
                String aid = pm.group(1);
                int pi = Integer.parseInt(pm.group(2));
                int ei = Integer.parseInt(pm.group(3));
                real = playUrl(aid, pi, ei, href);
            } else if (href.contains(".m3u8")) {
                real = href;
            }
            if (real == null || real.isEmpty()) {
                out.put("parse", 1);
                out.put("url", href);
            } else {
                out.put("parse", 0);
                out.put("url", real);
            }
            out.put("flag", flag == null ? "" : flag);
            out.put("header", "");
        } catch (Throwable e) {
            SpiderDebug.log("HxAnime play err " + e);
        }
        return out.toString();
    }

    /** 走 /playinfo 拿密文 → 解密 → 返回 m3u8 */
    private String playUrl(String aid, int pi, int ei, String page) {
        try {
            // 拿会话 cookie（t1/k1）
            fetch(page, true);
            String r1 = playinfo(aid, pi, ei, page);
            if (!r1.isEmpty()) return r1;
            // 站点只有第一条线路（playindex=0）有播放数据，其它线路回退到第一条
            if (pi != 0) return playinfo(aid, 0, ei, page);
        } catch (Throwable e) {
            SpiderDebug.log("HxAnime playUrl err " + e);
        }
        return "";
    }

    private String playinfo(String aid, int pi, int ei, String page) {
        String api = base + "/playinfo?aid=" + aid + "&playindex=" + pi + "&epindex=" + ei + "&r=0." + (System.currentTimeMillis() % 1000000);
        for (int round = 0; round < 3; round++) {
            HttpURLConnection conn = null;
            String text;
            try {
                conn = (HttpURLConnection) new URL(api).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(20000);
                conn.setRequestProperty("User-Agent", UA);
                conn.setRequestProperty("Referer", page);
                conn.setRequestProperty("Accept", "*/*");
                conn.setRequestProperty("X-Requested-With", "XMLHttpRequest");
                String ck = cookieHeader();
                if (!ck.isEmpty()) conn.setRequestProperty("Cookie", ck);
                InputStream in = conn.getInputStream();
                text = new String(readAll(in), "UTF-8").trim();
            } catch (Throwable e) {
                SpiderDebug.log("HxAnime playinfo fail " + e);
                return "";
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (text.startsWith("ipchk")) {
                long now = System.currentTimeMillis();
                cookies.put("k2", String.valueOf(now - COOKIE_OFFSET));
                cookies.put("t2", String.valueOf(now));
                continue;
            }
            if (!text.startsWith("{")) return pickUrl(decode(text));
            return pickUrl(text);
        }
        return "";
    }

    private String pickUrl(String json) {
        if (json == null) return "";
        String t = json.trim();
        if (!t.startsWith("{")) return "";
        try {
            JSONObject o = new JSONObject(t);
            String v = o.optString("vurl", "");
            if (v != null && v.startsWith("http")) return v;
            String p = o.optString("purl", "");
            if (v != null && !v.isEmpty() && p != null && p.startsWith("http")) return p + v;
        } catch (Throwable e) {
            SpiderDebug.log("HxAnime json err " + e);
        }
        return "";
    }

    /** pck.js 里的还原算法：逐字节偏移后倒序拼接 */
    private static String decode(String hex) {
        if (hex == null) return "";
        String s = hex.trim();
        int L = s.length();
        if (L < 4 || (L & 1) != 0) return "";
        StringBuilder sb = new StringBuilder(L / 2);
        int half = L / 2;
        for (int i = 0; i < L; i += 2) {
            int b;
            try {
                b = Integer.parseInt(s.substring(i, i + 2), 16);
            } catch (Throwable e) {
                return "";
            }
            int v = (b + 0x100000 - 0x943) - ((half - 1) - (i / 2));
            v &= 0xFF;
            sb.append((char) v);
        }
        return sb.reverse().toString();
    }
}
