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
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 时光影库 movtimes.com —— 苹果CMS10(myui 主题) 网页站爬虫
 * 列表/详情/播放/搜索全部走 HTML；播放页 player_data 直接给出 m3u8（encrypt=0）。
 * 弹幕由 App 侧（配置中心弹幕管理）按 片名+集名 匹配加载，本站无需额外处理。
 */
public class MovTimes extends Spider {

    private static final String SITE = "https://www.movtimes.com";
    private static final String UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static final Pattern P_ITEM = Pattern.compile("<a class=\"myui-vodlist__thumb[^\"]*\"([^>]*)>", Pattern.DOTALL);
    private static final Pattern P_ID = Pattern.compile("href=\"/vod/(\\d+)\\.html\"");
    private static final Pattern P_TITLE = Pattern.compile("title=\"([^\"]*)\"");
    private static final Pattern P_PIC = Pattern.compile("data-original=\"([^\"]+)\"");
    private static final Pattern P_NAME = Pattern.compile("<span class=\"pic-title-bottom[^\"]*\">([^<]+)</span>");
    private static final Pattern P_TAG = Pattern.compile("<span class=\"tag\"[^>]*>([^<]+)</span>");

    @Override
    public void init(Context context, String extend) {
        super.init(context, extend);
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
            conn.setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Referer", SITE + "/");
            int code = conn.getResponseCode();
            InputStream in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) return "";
            String text = new String(readAll(in), "UTF-8");
            if (code >= 400) SpiderDebug.log("MovTimes http " + code + " " + url);
            return text;
        } catch (Throwable e) {
            SpiderDebug.log("MovTimes fetch fail " + url + " : " + e);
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

    /* ==================== parse helpers ==================== */

    private List<JSONObject> parseItems(String html) {
        LinkedHashMap<String, JSONObject> out = new LinkedHashMap<>();
        Matcher m = P_ITEM.matcher(html);
        while (m.find()) {
            String attrs = m.group(1);
            Matcher idm = P_ID.matcher(attrs);
            if (!idm.find()) continue;
            String id = idm.group(1);
            if (out.containsKey(id)) continue;
            String name = "";
            Matcher tm = P_TITLE.matcher(attrs);
            if (tm.find()) name = clean(tm.group(1));
            String pic = "";
            Matcher pm = P_PIC.matcher(attrs);
            if (pm.find()) pic = pm.group(1);
            int end = html.indexOf("</a>", m.end());
            String block = end > m.end() ? html.substring(m.end(), Math.min(end, m.end() + 1500)) : "";
            if (name.isEmpty()) {
                Matcher nm = P_NAME.matcher(block);
                if (nm.find()) name = clean(nm.group(1));
            }
            String remark = "";
            Matcher gm = P_TAG.matcher(block);
            while (gm.find()) {
                remark = clean(gm.group(1));
                break;
            }
            if (name.isEmpty()) continue;
            try {
                JSONObject o = new JSONObject();
                o.put("vod_id", id);
                o.put("vod_name", name);
                if (!pic.isEmpty()) {
                    if (pic.startsWith("/")) pic = SITE + pic;
                    o.put("vod_pic", pic);
                }
                if (!remark.isEmpty()) o.put("vod_remarks", remark);
                out.put(id, o);
            } catch (Throwable ignored) {
            }
        }
        return new ArrayList<>(out.values());
    }

    private String first(String html, String regex) {
        Matcher m = Pattern.compile(regex, Pattern.DOTALL).matcher(html);
        return m.find() ? clean(m.group(1)) : "";
    }

    private String field(String html, String label) {
        Matcher m = Pattern.compile("<span class=\"text-muted[^\"]*\">" + label + "：</span>([\\s\\S]{0,600}?)</p>", Pattern.DOTALL).matcher(html);
        if (!m.find()) return "";
        return stripTags(m.group(1)).trim();
    }

    /** 取「标签：<a>值</a>」形式的单值字段（分类/地区/年份这类同一行多字段的场景必须用锚点，别用 field） */
    private String anchorField(String html, String label) {
        Matcher m = Pattern.compile("<span class=\"text-muted[^\"]*\">" + label + "：</span>\\s*<a[^>]*>([^<]+)</a>", Pattern.DOTALL).matcher(html);
        return m.find() ? clean(m.group(1)) : "";
    }

    private static String stripTags(String s) {
        String t = s.replaceAll("<[^>]+>", " ");
        t = clean(t);
        return t.replaceAll("\\s+", " ").replace('\u00a0', ' ').trim();
    }

    private static String clean(String s) {
        if (s == null) return "";
        String t = s.replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&nbsp;", " ").replace("\u00a0", " ");
        Matcher m = Pattern.compile("&#(\\d+);").matcher(t);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            try {
                m.appendReplacement(sb, String.valueOf((char) Integer.parseInt(m.group(1))));
            } catch (Throwable ignored) {
            }
        }
        m.appendTail(sb);
        return sb.toString().trim();
    }

    private static String join(List<String> parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) sb.append(sep);
            sb.append(parts.get(i));
        }
        return sb.toString();
    }

    /* ==================== spider api ==================== */

    @Override
    public String homeContent(boolean filter) {
        String html = fetch(SITE + "/");
        JSONObject result = new JSONObject();
        try {
            LinkedHashMap<String, String> cats = new LinkedHashMap<>();
            HashMap<String, String> found = new HashMap<>();
            Matcher cm = Pattern.compile("<a href=\"/type/([a-z0-9\\-]+)\\.html\"[^>]*>([\\s\\S]{0,120}?)</a>").matcher(html);
            while (cm.find()) {
                String slug = cm.group(1);
                String cname = stripTags(cm.group(2));
                if (!cname.isEmpty() && cname.length() <= 16 && !found.containsKey(slug)) found.put(slug, cname);
            }
            String[][] known = {
                    {"chinese-classic-movies", "华语经典"},
                    {"western-classic-movies", "欧美经典"},
                    {"japanese-classic-movies", "日本经典"},
                    {"korean-classic-movies", "韩国经典"},
                    {"other-classic-movies", "其他经典"},
                    {"classic-movies", "经典电影"},
                    {"high-score-movies", "高分电影"}
            };
            for (String[] k : known) cats.put(k[0], found.containsKey(k[0]) ? found.get(k[0]) : k[1]);
            for (Map.Entry<String, String> e : found.entrySet()) {
                if (!cats.containsKey(e.getKey())) cats.put(e.getKey(), e.getValue());
            }
            JSONArray classes = new JSONArray();
            for (Map.Entry<String, String> e : cats.entrySet()) {
                JSONObject c = new JSONObject();
                c.put("type_id", e.getKey());
                c.put("type_name", e.getValue());
                classes.put(c);
            }
            result.put("class", classes);

            // fongmi 首页只认扁平 list（App 会把海报按列自动分行），不支持 {"videos":[...]} 多行结构
            JSONArray videos = new JSONArray();
            HashMap<String, String> seen = new HashMap<>();
            String[] panels = html.split("<div class=\"myui-panel");
            for (int i = 1; i < panels.length && videos.length() < 120; i++) {
                for (JSONObject o : parseItems(panels[i])) {
                    String vid = o.optString("vod_id");
                    if (seen.containsKey(vid)) continue;
                    seen.put(vid, "1");
                    videos.put(o);
                    if (videos.length() >= 120) break;
                }
            }
            if (videos.length() == 0) {
                for (JSONObject o : parseItems(html)) {
                    String vid = o.optString("vod_id");
                    if (seen.containsKey(vid)) continue;
                    seen.put(vid, "1");
                    videos.put(o);
                }
            }
            result.put("list", videos);
        } catch (Throwable e) {
            SpiderDebug.log("MovTimes home err " + e);
        }
        return result.toString();
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        int page = 1;
        try {
            page = Math.max(1, Integer.parseInt(pg.trim()));
        } catch (Throwable ignored) {
        }
        String url = SITE + "/type/" + tid + ".html";
        if (page > 1) url = SITE + "/type/" + tid + "/" + page + ".html";
        String html = fetch(url);
        JSONObject result = new JSONObject();
        try {
            List<JSONObject> items = parseItems(html);
            JSONArray list = new JSONArray();
            for (JSONObject o : items) list.put(o);
            result.put("list", list);
            int pagecount = 0;
            Matcher pm = Pattern.compile("/type/" + Pattern.quote(tid) + "/(\\d+)\\.html").matcher(html);
            while (pm.find()) {
                try {
                    pagecount = Math.max(pagecount, Integer.parseInt(pm.group(1)));
                } catch (Throwable ignored) {
                }
            }
            if (pagecount < page) pagecount = items.isEmpty() ? page : page + 1;
            result.put("page", page);
            result.put("pagecount", pagecount);
            result.put("limit", Math.max(items.size(), 1));
            result.put("total", pagecount * Math.max(items.size(), 1));
        } catch (Throwable e) {
            SpiderDebug.log("MovTimes category err " + e);
        }
        return result.toString();
    }

    @Override
    public String detailContent(List<String> ids) {
        String id = ids.get(0).trim();
        String html = fetch(SITE + "/vod/" + id + ".html");
        JSONObject result = new JSONObject();
        try {
            JSONObject vod = new JSONObject();
            vod.put("vod_id", id);
            String name = first(html, "<h1 class=\"title\">([^<]+)</h1>");
            vod.put("vod_name", name);

            String pic = "";
            Matcher pm = Pattern.compile("class=\"myui-content__thumb\"[\\s\\S]{0,800}?data-original=\"([^\"]+)\"").matcher(html);
            if (pm.find()) pic = pm.group(1);
            if (pic.startsWith("/")) pic = SITE + pic;
            vod.put("vod_pic", pic);

            String update = first(html, "<span class=\"text-muted\">更新：</span><span class=\"text-red\">([^<]+)</span>");
            if (update.contains("/")) update = update.substring(0, update.indexOf('/'));
            vod.put("vod_remarks", update);
            vod.put("vod_year", anchorField(html, "年份"));
            vod.put("vod_area", anchorField(html, "地区"));
            vod.put("vod_actor", field(html, "主演"));
            vod.put("vod_director", field(html, "导演"));
            vod.put("vod_content", first(html, "<meta name=\"description\" content=\"([^\"]*)\""));
            String lang = field(html, "语言");
            if (!lang.isEmpty()) vod.put("vod_lang", lang);
            String cate = anchorField(html, "分类");
            if (!cate.isEmpty()) vod.put("vod_class", cate);

            // 线路名（tab: #playlistN -> 线路X）
            HashMap<String, String> tabNames = new HashMap<>();
            Matcher tm = Pattern.compile("href=\"#playlist(\\d+)\"[^>]*>([^<]+)</a>").matcher(html);
            while (tm.find()) tabNames.put(tm.group(1), clean(tm.group(2)));

            // 剧集：/play/<id>s<S>n<N>.html
            LinkedHashMap<String, TreeMap<Integer, String>> srcEps = new LinkedHashMap<>();
            Matcher lm = Pattern.compile("/play/(\\d+)s(\\d+)n(\\d+)\\.html\"[^>]*>([^<]+)</a>").matcher(html);
            while (lm.find()) {
                String s = lm.group(2);
                int n;
                try {
                    n = Integer.parseInt(lm.group(3));
                } catch (Throwable e) {
                    continue;
                }
                String label = clean(lm.group(4));
                String pid = lm.group(1) + "s" + s + "n" + n;
                TreeMap<Integer, String> eps = srcEps.get(s);
                if (eps == null) {
                    eps = new TreeMap<>();
                    srcEps.put(s, eps);
                }
                if (!eps.containsKey(n)) eps.put(n, (label.isEmpty() ? ("第" + n + "集") : label) + "$" + pid);
            }

            List<String> froms = new ArrayList<>();
            List<String> urls = new ArrayList<>();
            for (Map.Entry<String, TreeMap<Integer, String>> e : srcEps.entrySet()) {
                String s = e.getKey();
                String from = tabNames.get(s);
                if (from == null || from.isEmpty()) from = "线路" + s;
                froms.add(from);
                urls.add(join(new ArrayList<>(e.getValue().values()), "#"));
            }
            vod.put("vod_play_from", join(froms, "$$$"));
            vod.put("vod_play_url", join(urls, "$$$"));

            JSONArray list = new JSONArray();
            list.put(vod);
            result.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("MovTimes detail err " + e);
        }
        return result.toString();
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) {
        JSONObject result = new JSONObject();
        try {
            String url = SITE + "/so.html?wd=" + URLEncoder.encode(key, "UTF-8");
            String html = fetch(url);
            JSONArray list = new JSONArray();
            for (JSONObject o : parseItems(html)) list.put(o);
            result.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("MovTimes search err " + e);
        }
        return result.toString();
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        JSONObject result = new JSONObject();
        try {
            String html = fetch(SITE + "/play/" + id + ".html");
            String url = "";
            Matcher m = Pattern.compile("player_data=(\\{[\\s\\S]*?\\})</script>").matcher(html);
            if (m.find()) {
                JSONObject data = new JSONObject(m.group(1));
                url = data.optString("url", "");
                if (url.isEmpty()) url = data.optString("url_next", "");
                if (url.isEmpty()) url = data.optString("link_next", "");
            }
            if (url.startsWith("/")) url = SITE + url;
            result.put("parse", 0);
            result.put("playUrl", "");
            result.put("url", url);
            JSONObject header = new JSONObject();
            header.put("User-Agent", UA);
            header.put("Referer", SITE + "/");
            result.put("header", header.toString());
        } catch (Throwable e) {
            SpiderDebug.log("MovTimes play err " + e);
        }
        return result.toString();
    }

    @Override
    public boolean manualVideoCheck() {
        return false;
    }

    @Override
    public boolean isVideoFormat(String url) {
        return url != null && (url.contains(".m3u8") || url.contains(".mp4"));
    }
}
