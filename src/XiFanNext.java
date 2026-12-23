package com.github.catvod.spider;

import android.content.Context;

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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 稀饭next —— 稀饭动漫 Next（next.xifanacg.com）官方 JSON 接口
 * 纯 API：Supabase REST（分类/列表）+ RPC（搜索/详情）+ Edge Function（取播放地址）。
 * 播放接口直接返回 mp4 / m3u8 直链，并带 candidates 备用线路，无需解析器。
 * 弹幕由 App 侧（配置中心弹幕管理）按 片名+集名 匹配加载，本站无需额外处理。
 */
public class XiFanNext extends Spider {

    private static final String API = "https://api.xifanacg.com";
    private static final String WEB = "https://next.xifanacg.com";
    private static final String PUB = "sb_publishable_OBIVAWACIX6lPXrO98_z24_HcsmalkA";
    private static final String UA = "Mozilla/5.0 (Linux; Android 12) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static final int PAGE_SIZE = 20;

    private static final String[][] TYPES = {
            {"1", "连载新番"},
            {"2", "完结旧番"},
            {"3", "剧场版"},
            {"4", "美漫"}
    };

    @Override
    public void init(Context context, String extend) {
        super.init(context, extend);
    }

    /* ==================== http ==================== */

    private HttpURLConnection open(String url, String method) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(20000);
        conn.setRequestMethod(method);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "application/json, text/plain, */*");
        conn.setRequestProperty("Accept-Encoding", "identity");
        conn.setRequestProperty("apikey", PUB);
        conn.setRequestProperty("Authorization", "Bearer " + PUB);
        conn.setRequestProperty("Origin", WEB);
        conn.setRequestProperty("Referer", WEB + "/");
        if ("POST".equals(method)) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
        }
        return conn;
    }

    private String body(HttpURLConnection conn) {
        try {
            int code = conn.getResponseCode();
            InputStream in = (code >= 200 && code < 400) ? conn.getInputStream() : conn.getErrorStream();
            if (in == null) return "";
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            String text = new String(bos.toByteArray(), "UTF-8");
            if (code >= 400) SpiderDebug.log("XiFanNext http " + code + " " + conn.getURL());
            return text;
        } catch (Throwable e) {
            SpiderDebug.log("XiFanNext body err " + e);
            return "";
        } finally {
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    private String get(String url) {
        try {
            return body(open(url, "GET"));
        } catch (Throwable e) {
            SpiderDebug.log("XiFanNext get err " + url + " " + e);
            return "";
        }
    }

    /** GET 并带回 Content-Range（用于取总数） */
    private String[] getWithTotal(String url, int from, int to) {
        HttpURLConnection conn = null;
        try {
            conn = open(url, "GET");
            conn.setRequestProperty("Prefer", "count=exact");
            conn.setRequestProperty("Range-Unit", "items");
            conn.setRequestProperty("Range", from + "-" + to);
            String total = conn.getHeaderField("Content-Range");
            String text = body(conn);
            return new String[]{text, total == null ? "" : total};
        } catch (Throwable e) {
            SpiderDebug.log("XiFanNext getWithTotal err " + e);
            return new String[]{"", ""};
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private String post(String url, String json) {
        HttpURLConnection conn = null;
        try {
            conn = open(url, "POST");
            OutputStream os = conn.getOutputStream();
            os.write(json.getBytes("UTF-8"));
            os.flush();
            os.close();
            return body(conn);
        } catch (Throwable e) {
            SpiderDebug.log("XiFanNext post err " + url + " " + e);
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

    /* ==================== helpers ==================== */

    private static String str(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) return "";
        String s = o.optString(key, "");
        if (s == null || "null".equals(s)) return "";
        return s;
    }

    /** 字段可能是字符串、null 或 JSON 数组（演员/标签），统一取文本；空数组返回空串 */
    private static String txt(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) return "";
        Object v = o.opt(key);
        if (v instanceof JSONArray) {
            JSONArray arr = (JSONArray) v;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                String item = arr.optString(i, "");
                if (item == null || item.isEmpty() || "null".equals(item)) continue;
                if (sb.length() > 0) sb.append(" ");
                sb.append(item);
            }
            return sb.toString().trim();
        }
        String s = str(o, key);
        return "[]".equals(s) || "{}".equals(s) ? "" : s;
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace("$", "＄").replace("#", "＃").replace("$$$", " ").trim();
    }

    private static String stripHtml(String s) {
        if (s == null) return "";
        return s.replaceAll("<[^>]+>", "").replace("&nbsp;", " ").replace("&amp;", "&")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").trim();
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Throwable e) {
            return s;
        }
    }

    /** 集数备注：全 12 话 / 更新至 5 话 */
    private JSONObject item(JSONObject a) throws Exception {
        JSONObject v = new JSONObject();
        String id = str(a, "id");
        v.put("vod_id", id);
        v.put("vod_name", str(a, "title"));
        v.put("vod_pic", str(a, "cover_url"));
        int total = a.optInt("total_episodes", 0);
        int cur = a.optInt("current_episodes", 0);
        boolean fin = a.optBoolean("is_finished", false);
        String remark;
        if (total > 0 && (fin || cur >= total)) remark = "全" + total + "话";
        else if (cur > 0) remark = "更新至" + cur + "话";
        else if (total > 0) remark = "共" + total + "话";
        else remark = "";
        v.put("vod_remarks", remark);
        int year = a.optInt("release_year", 0);
        if (year > 0) v.put("vod_year", String.valueOf(year));
        String score = str(a, "bangumi_score");
        if (!score.isEmpty()) v.put("vod_douban_score", score);
        return v;
    }

    private static final String SELECT = "id,title,cover_url,total_episodes,current_episodes,is_finished,release_year,bangumi_score,type_id";

    private String listUrl(String tid, String order, String year, int from, int to) {
        StringBuilder sb = new StringBuilder(API).append("/rest/v1/animes?select=").append(SELECT);
        sb.append("&is_published=eq.true&nsfw=not.is.true");
        if (tid != null && !tid.isEmpty()) sb.append("&type_id=eq.").append(tid);
        if (year != null && !year.isEmpty()) sb.append("&release_year=eq.").append(year);
        sb.append("&order=").append(order).append(".desc");
        sb.append("&limit=").append(to - from + 1);
        sb.append("&offset=").append(from);
        return sb.toString();
    }

    /* ==================== api ==================== */

    @Override
    public String homeContent(boolean filter) {
        JSONObject result = new JSONObject();
        try {
            JSONObject filterMap = new JSONObject();
            JSONArray classes = new JSONArray();
            for (String[] t : TYPES) {
                JSONObject c = new JSONObject();
                c.put("type_id", t[0]);
                c.put("type_name", t[1]);
                classes.put(c);
            }
            result.put("class", classes);

            JSONArray sorts = new JSONArray();
            sorts.put(fv("最近更新", "updated_at"));
            sorts.put(fv("最多播放", "view_count"));
            sorts.put(fv("评分最高", "bangumi_score"));
            JSONObject sortFilter = new JSONObject();
            sortFilter.put("key", "sort");
            sortFilter.put("name", "排序");
            sortFilter.put("value", sorts);
            JSONArray years = new JSONArray();
            years.put(fv("全部", ""));
            for (int y = 2026; y >= 2015; y--) years.put(fv(y + "年", String.valueOf(y)));
            JSONObject yearFilter = new JSONObject();
            yearFilter.put("key", "year");
            yearFilter.put("name", "年代");
            yearFilter.put("value", years);
            // ⚠️ fongmi 的 filters 是 Map<String,List<Filter>>（按 type_id 分组），
            // 直接给数组会让 FilterAdapter.getAsJsonObject() 抛异常 → 整个 homeContent 解析失败 → 首页空白
            for (String[] t : TYPES) {
                JSONArray one = new JSONArray();
                one.put(sortFilter);
                one.put(yearFilter);
                filterMap.put(t[0], one);
            }
            result.put("filters", filterMap);

            // fongmi 首页只认扁平 list（App 按列自动分行），不支持 {"videos":[...]} 多行结构
            String[] r = getWithTotal(listUrl("", "updated_at", "", 0, 59), 0, 59);
            JSONArray list = new JSONArray();
            try {
                JSONArray arr = new JSONArray(r[0]);
                HashMap<String, String> seen = new HashMap<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject v = item(arr.getJSONObject(i));
                    String id = v.optString("vod_id");
                    if (id.isEmpty() || seen.containsKey(id)) continue;
                    seen.put(id, "1");
                    list.put(v);
                }
            } catch (Throwable e) {
                SpiderDebug.log("XiFanNext home parse err " + e);
            }
            result.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("XiFanNext home err " + e);
        }
        return result.toString();
    }

    private static JSONObject fv(String name, String value) throws Exception {
        JSONObject o = new JSONObject();
        o.put("n", name);
        o.put("v", value);
        return o;
    }

    @Override
    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) {
        int page = 1;
        try {
            page = Math.max(1, Integer.parseInt(pg.trim()));
        } catch (Throwable ignored) {
        }
        String order = extend != null && extend.get("sort") != null && !extend.get("sort").isEmpty() ? extend.get("sort") : "updated_at";
        String year = extend != null && extend.get("year") != null ? extend.get("year") : "";
        if (!"view_count".equals(order) && !"bangumi_score".equals(order) && !"updated_at".equals(order)) order = "updated_at";

        int from = (page - 1) * PAGE_SIZE;
        int to = from + PAGE_SIZE - 1;
        String[] r = getWithTotal(listUrl(tid, order, year, from, to), from, to);

        JSONObject result = new JSONObject();
        try {
            JSONArray list = new JSONArray();
            JSONArray arr = new JSONArray(r[0]);
            for (int i = 0; i < arr.length(); i++) list.put(item(arr.getJSONObject(i)));
            result.put("list", list);

            int total = 0;
            String cr = r[1];
            int slash = cr.lastIndexOf('/');
            if (slash >= 0) {
                try {
                    total = Integer.parseInt(cr.substring(slash + 1).trim());
                } catch (Throwable ignored) {
                }
            }
            int pagecount;
            if (total > 0) pagecount = (total + PAGE_SIZE - 1) / PAGE_SIZE;
            else pagecount = arr.length() < PAGE_SIZE ? page : page + 1;
            if (pagecount < page) pagecount = page;
            result.put("page", page);
            result.put("pagecount", pagecount);
            result.put("limit", PAGE_SIZE);
            result.put("total", total > 0 ? total : pagecount * PAGE_SIZE);
        } catch (Throwable e) {
            SpiderDebug.log("XiFanNext category err " + e);
        }
        return result.toString();
    }

    @Override
    public String detailContent(List<String> ids) {
        String id = ids.get(0).trim();
        JSONObject result = new JSONObject();
        try {
            JSONObject req = new JSONObject();
            req.put("p_id", Integer.parseInt(id));
            JSONObject detail = new JSONObject(post(API + "/rest/v1/rpc/get_anime_detail", req.toString()));

            JSONObject a = detail.optJSONObject("anime");
            if (a == null) a = new JSONObject();

            JSONObject vod = new JSONObject();
            vod.put("vod_id", id);
            vod.put("vod_name", str(a, "title"));
            vod.put("vod_pic", str(a, "cover_url"));
            String desc = stripHtml(txt(a, "description"));
            if (desc.isEmpty()) desc = stripHtml(str(a, "title_original"));
            vod.put("vod_content", desc);
            String year = str(a, "release_year");
            if (!year.isEmpty()) vod.put("vod_year", year);
            String area = str(a, "region");
            if (!area.isEmpty()) vod.put("vod_area", area);
            String actor = stripHtml(txt(a, "actors"));
            if (!actor.isEmpty()) vod.put("vod_actor", actor);
            String director = stripHtml(txt(a, "director"));
            if (!director.isEmpty()) vod.put("vod_director", director);
            String score = str(a, "bangumi_score");
            if (!score.isEmpty()) vod.put("vod_douban_score", score);
            String remarks = str(a, "remarks");
            int total = a.optInt("total_episodes", 0);
            int cur = a.optInt("current_episodes", 0);
            if (remarks.isEmpty() && total > 0) remarks = cur >= total ? "全" + total + "话" : "更新至" + cur + "话";
            vod.put("vod_remarks", remarks);
            vod.put("type_name", "");
            vod.put("vod_pubdate", "");

            JSONArray sources = detail.optJSONArray("sources");
            StringBuilder from = new StringBuilder();
            StringBuilder urls = new StringBuilder();
            int lineCount = 0;
            if (sources != null) {
                for (int i = 0; i < sources.length(); i++) {
                    JSONObject s = sources.getJSONObject(i);
                    String sname = str(s, "name");
                    String sid = str(s, "id");
                    JSONArray eps = s.optJSONArray("episodes");
                    if (eps == null || eps.length() == 0) continue;
                    // 按集数排序，避免平台返回顺序错乱
                    List<JSONObject> ordered = new ArrayList<>();
                    for (int k = 0; k < eps.length(); k++) ordered.add(eps.getJSONObject(k));
                    Collections.sort(ordered, new Comparator<JSONObject>() {
                        @Override
                        public int compare(JSONObject x, JSONObject y) {
                            return Double.compare(x.optDouble("episode_number", 0), y.optDouble("episode_number", 0));
                        }
                    });
                    StringBuilder one = new StringBuilder();
                    for (int k = 0; k < ordered.size(); k++) {
                        JSONObject ep = ordered.get(k);
                        String eid = str(ep, "id");
                        if (eid.isEmpty()) continue;
                        double num = ep.optDouble("episode_number", k + 1);
                        String title = clean(str(ep, "title"));
                        String epName;
                        if (num == Math.floor(num) && num > 0) {
                            int n = (int) num;
                            epName = "第" + n + "话" + (title.isEmpty() ? "" : " " + title);
                        } else epName = title.isEmpty() ? "第" + (k + 1) + "话" : title;
                        if (one.length() > 0) one.append("#");
                        one.append(epName).append("$").append(eid).append("|").append(sid);
                    }
                    if (one.length() == 0) continue;
                    if (lineCount > 0) {
                        from.append("$$$");
                        urls.append("$$$");
                    }
                    from.append(clean(sname.isEmpty() ? ("线路" + (lineCount + 1)) : sname));
                    urls.append(one);
                    lineCount++;
                }
            }
            vod.put("vod_play_from", from.toString());
            vod.put("vod_play_url", urls.toString());

            JSONArray list = new JSONArray();
            list.put(vod);
            result.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("XiFanNext detail err " + e);
        }
        return result.toString();
    }

    @Override
    public String searchContent(String key, boolean quick) {
        return searchContent(key, quick, "1");
    }

    @Override
    public String searchContent(String key, boolean quick, String pg) {
        int page = 1;
        try {
            page = Math.max(1, Integer.parseInt(pg.trim()));
        } catch (Throwable ignored) {
        }
        JSONObject result = new JSONObject();
        try {
            JSONObject req = new JSONObject();
            req.put("search_term", key);
            req.put("page_number", page);
            req.put("items_per_page", PAGE_SIZE);
            req.put("sort_by", "bangumi_score");
            req.put("sort_order", "desc");
            req.put("filter_only_published", true);
            String text = post(API + "/rest/v1/rpc/search_animes", req.toString());
            JSONArray arr = new JSONArray(text);
            JSONArray list = new JSONArray();
            HashMap<String, String> seen = new HashMap<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject a = arr.getJSONObject(i);
                JSONObject v = item(a);
                String id = v.optString("vod_id");
                if (id.isEmpty() || seen.containsKey(id)) continue;
                seen.put(id, "1");
                list.put(v);
            }
            result.put("list", list);
        } catch (Throwable e) {
            SpiderDebug.log("XiFanNext search err " + e);
        }
        return result.toString();
    }

    @Override
    public String playerContent(String flag, String id, List<String> vipFlags) {
        JSONObject result = new JSONObject();
        try {
            String raw = id.trim();
            String eid = raw;
            String sid = "";
            int bar = raw.indexOf('|');
            if (bar > 0) {
                eid = raw.substring(0, bar);
                sid = raw.substring(bar + 1);
            }
            JSONObject req = new JSONObject();
            req.put("action", "fallback");
            req.put("episode_id", Integer.parseInt(eid.trim()));
            JSONObject resp = new JSONObject(post(API + "/functions/v1/issue-web-playback", req.toString()));

            String url = str(resp, "url");
            JSONArray cands = resp.optJSONArray("candidates");
            if (cands != null && !sid.isEmpty()) {
                for (int i = 0; i < cands.length(); i++) {
                    JSONObject c = cands.getJSONObject(i);
                    if (sid.equals(str(c, "source_id"))) {
                        String cu = str(c, "url");
                        if (!cu.isEmpty()) {
                            url = cu;
                            break;
                        }
                    }
                }
            }
            if (url.isEmpty() && cands != null && cands.length() > 0) url = str(cands.getJSONObject(0), "url");

            result.put("parse", 0);
            result.put("playUrl", "");
            result.put("url", url);
            JSONObject header = new JSONObject();
            header.put("User-Agent", UA);
            header.put("Referer", WEB + "/");
            result.put("header", header.toString());
        } catch (Throwable e) {
            SpiderDebug.log("XiFanNext play err " + e);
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
