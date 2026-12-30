package com.mincheol.metrobusalarm.data;

import android.content.Context;

import com.mincheol.metrobusalarm.model.RouteLeg;
import com.mincheol.metrobusalarm.model.StopPoint;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 수도권 지하철 노선·역 데이터(assets/subway_data.json)와 최소환승·최단 경로 탐색(Dijkstra).
 */
public class SubwayRepository {
    private static final double TRANSFER_PENALTY_SEC = 500.0; // 환승 1회를 약 8분 비용으로 계산(최소환승 우선)
    private static SubwayRepository instance;

    public static class StationInfo {
        public String name = "";
        public double lat = 0.0, lng = 0.0;
        public List<String> lineIds = new ArrayList<>();
        public List<String> ids = new ArrayList<>();
        public String linesDisplay = "";
    }

    public static class LineInfo {
        public String id = "", name = "", color = "#3D7BFF", apiName = "", note = "";
        public int subwayId = 0;
        public Set<String> expressStops = new HashSet<>();
        public List<String> stations = new ArrayList<>();
        /** v2.2 노선도 그리기용: 지선별 역 순서 (각 지선 = 운행 순서대로 나열한 역 이름 목록). */
        public List<List<String>> branches = new ArrayList<>();
    }

    private static class Edge {
        final String to;
        final double sec;

        Edge(String to, double sec) {
            this.to = to;
            this.sec = sec;
        }
    }

    private static class Node {
        final double cost;
        final String station;
        final String lineId;

        Node(double cost, String station, String lineId) {
            this.cost = cost;
            this.station = station;
            this.lineId = lineId;
        }
    }

    private final Map<String, StationInfo> stations = new LinkedHashMap<>();
    private final Map<String, LineInfo> lines = new LinkedHashMap<>();
    private final Map<String, Map<String, List<Edge>>> lineAdj = new HashMap<>();
    private final Map<Integer, LineInfo> bySubwayId = new HashMap<>();
    private final List<StationInfo> ordered = new ArrayList<>();

    public static synchronized SubwayRepository get(Context context) {
        if (instance == null) {
            try {
                InputStream is = context.getApplicationContext().getAssets().open("subway_data.json");
                StringBuilder sb = new StringBuilder();
                BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
                br.close();
                instance = new SubwayRepository(sb.toString());
            } catch (Exception e) {
                instance = new SubwayRepository("{}");
            }
        }
        return instance;
    }

    /** Visible for unit tests (JVM, no Android Context). */
    public SubwayRepository(String json) {
        try {
            load(json);
        } catch (Exception ignored) {
        }
    }

    private void load(String json) throws Exception {
        JSONObject root = new JSONObject(json);

        // 1) 역 마스터(좌표) 먼저 적재 — 간선 가중치 계산에 좌표가 필요
        JSONObject stObj = root.optJSONObject("stations");
        if (stObj != null) {
            Iterator<String> it = stObj.keys();
            while (it.hasNext()) {
                String name = it.next();
                JSONObject so = stObj.getJSONObject(name);
                StationInfo si = new StationInfo();
                si.name = name;
                si.lat = so.optDouble("lat", 0.0);
                si.lng = so.optDouble("lng", 0.0);
                JSONArray ids = so.optJSONArray("ids");
                if (ids != null) {
                    for (int k = 0; k < ids.length(); k++) si.ids.add(ids.optString(k));
                }
                stationLinesFrom(si, so.optJSONArray("lines"));
                stations.put(name, si);
                ordered.add(si);
            }
        }

        // 2) 노선·구간(간선)
        JSONArray linesArr = root.optJSONArray("lines");
        if (linesArr != null) {
            for (int i = 0; i < linesArr.length(); i++) {
                JSONObject lo = linesArr.getJSONObject(i);
                LineInfo li = new LineInfo();
                li.id = lo.optString("id");
                li.name = lo.optString("name");
                li.color = lo.optString("color", "#3D7BFF");
                li.apiName = lo.optString("apiName", li.name);
                li.subwayId = lo.optInt("subwayId", 0);
                li.note = lo.optString("note", "");
                JSONArray ex = lo.optJSONArray("expressStops");
                if (ex != null) {
                    for (int k = 0; k < ex.length(); k++) li.expressStops.add(ex.getString(k));
                }
                Map<String, List<Edge>> adj = new HashMap<>();
                JSONArray branches = lo.optJSONArray("branches");
                if (branches != null) {
                    for (int b = 0; b < branches.length(); b++) {
                        JSONObject bo = branches.getJSONObject(b);
                        JSONArray ss = bo.optJSONArray("stations");
                        if (ss == null) continue;
                        List<String> seq = new ArrayList<>();
                        for (int k = 0; k < ss.length(); k++) seq.add(ss.getString(k));
                        li.branches.add(seq);
                        for (int k = 0; k < seq.size(); k++) {
                            if (!li.stations.contains(seq.get(k))) li.stations.add(seq.get(k));
                            if (k == 0) continue;
                            String a = seq.get(k - 1);
                            String c = seq.get(k);
                            if (a.equals(c)) continue;
                            addEdge(adj, a, c);
                            addEdge(adj, c, a);
                        }
                    }
                }
                lines.put(li.id, li);
                lineAdj.put(li.id, adj);
                if (li.subwayId > 0) bySubwayId.put(li.subwayId, li);
            }
        }

        for (LineInfo li : lines.values()) {
            Map<String, List<Edge>> adj = lineAdj.get(li.id);
            if (adj == null) continue;
            for (String s : li.stations) {
                // make sure station exists in master
                if (!stations.containsKey(s)) {
                    StationInfo si = new StationInfo();
                    si.name = s;
                    stations.put(s, si);
                    ordered.add(si);
                }
                StationInfo si = stations.get(s);
                if (!si.lineIds.contains(li.id)) si.lineIds.add(li.id);
                // give an edge entry for single-node safety
                if (!adj.containsKey(s)) adj.put(s, new ArrayList<>());
            }
        }
        for (StationInfo si : stations.values()) {
            StringBuilder sb = new StringBuilder();
            for (String lid : si.lineIds) {
                LineInfo li = lines.get(lid);
                if (li == null) continue;
                if (sb.length() > 0) sb.append(" · ");
                sb.append(li.name);
            }
            si.linesDisplay = sb.toString();
        }
        Collections.sort(ordered, new Comparator<StationInfo>() {
            @Override
            public int compare(StationInfo a, StationInfo b) {
                return a.name.compareTo(b.name);
            }
        });
    }

    private void stationLinesFrom(StationInfo si, JSONArray arr) {
        if (arr == null) return;
        for (int k = 0; k < arr.length(); k++) si.lineIds.add(arr.optString(k));
    }

    private void addEdge(Map<String, List<Edge>> adj, String from, String to) {
        double meters = 0;
        StationInfo a = stations.get(from);
        StationInfo b = stations.get(to);
        if (a != null && b != null && a.lat != 0.0 && b.lat != 0.0) {
            meters = haversineMeters(a.lat, a.lng, b.lat, b.lng);
        }
        double sec = 60.0 + meters / 12.0; // 정차 1분 + 약 43km/h 주행
        List<Edge> list = adj.get(from);
        if (list == null) {
            list = new ArrayList<>();
            adj.put(from, list);
        }
        list.add(new Edge(to, sec));
    }

    public int stationCount() {
        return stations.size();
    }

    public int lineCount() {
        return lines.size();
    }

    public StationInfo getStation(String name) {
        return stations.get(name);
    }

    public LineInfo getLine(String id) {
        return lines.get(id);
    }

    public LineInfo getLineBySubwayId(int subwayId) {
        return bySubwayId.get(subwayId);
    }

    public Map<String, LineInfo> getLines() {
        return lines;
    }

    /** 전체 역 목록 (이름순, 좌표 포함) — v2.2 노선도용. */
    public List<StationInfo> getAllStations() {
        return ordered;
    }

    /** 해당 역이 속한 노선 중 하나의 LineInfo (없으면 null). */
    public LineInfo primaryLineOf(String stationName) {
        StationInfo si = stations.get(stationName);
        if (si == null || si.lineIds.isEmpty()) return null;
        return lines.get(si.lineIds.get(0));
    }

    public boolean hasStation(String name) {
        return stations.containsKey(name);
    }

    public List<StationInfo> popularStations() {
        String[] names = {"병점", "서울", "시청", "구로", "신도림", "청량리", "수원", "영등포", "여의도", "강남"};
        List<StationInfo> list = new ArrayList<>();
        for (String n : names) {
            StationInfo s = stations.get(n);
            if (s != null) list.add(s);
        }
        return list;
    }

    public List<StationInfo> search(String query) {
        List<StationInfo> result = new ArrayList<>();
        if (query == null) return result;
        String q = query.trim().replace(" ", "");
        if (q.endsWith("역") && q.length() > 1) q = q.substring(0, q.length() - 1);
        if (q.isEmpty()) return result;
        final String fq = q;
        for (StationInfo s : ordered) {
            if (s.name.replace(" ", "").contains(fq)) result.add(s);
        }
        Collections.sort(result, new Comparator<StationInfo>() {
            @Override
            public int compare(StationInfo a, StationInfo b) {
                boolean ap = a.name.startsWith(fq);
                boolean bp = b.name.startsWith(fq);
                if (ap != bp) return ap ? -1 : 1;
                if (a.name.length() != b.name.length()) return a.name.length() - b.name.length();
                return a.name.compareTo(b.name);
            }
        });
        return result;
    }

    /** 서울 열린데이터광장 API에 넘길 역명 (괄호 구분 역명 보정). */
    public String apiStationName(String stationName) {
        if ("신촌(경의)".equals(stationName)) return "신촌(경의중앙선)";
        if ("양평(경의)".equals(stationName)) return "양평(경의중앙선)";
        if ("구리(별내)".equals(stationName)) return "구리";
        return stationName;
    }

    private StopPoint stopPoint(String station, LineInfo li) {
        StationInfo si = stations.get(station);
        StopPoint p = new StopPoint();
        p.name = station;
        if (si != null) {
            p.lat = si.lat;
            p.lng = si.lng;
            if (!si.ids.isEmpty()) p.id = si.ids.get(0);
        }
        p.express = li != null && li.expressStops.contains(station);
        return p;
    }

    /**
     * 최소환승·최단 경로 탐색. 출발역·도착역이 같으면 빈 목록, 경로가 없으면 null.
     */
    public List<RouteLeg> findRoute(String from, String to) {
        List<RouteLeg> legs = new ArrayList<>();
        if (!stations.containsKey(from) || !stations.containsKey(to)) return null;
        if (from.equals(to)) return legs;

        Map<String, Double> best = new HashMap<>();
        Map<String, String> prev = new HashMap<>();
        PriorityQueue<Node> pq = new PriorityQueue<>(new Comparator<Node>() {
            @Override
            public int compare(Node a, Node b) {
                return Double.compare(a.cost, b.cost);
            }
        });

        StationInfo src = stations.get(from);
        for (String lid : src.lineIds) {
            Map<String, List<Edge>> adj = lineAdj.get(lid);
            if (adj == null || !adj.containsKey(from)) continue;
            String key = from + "|" + lid;
            best.put(key, 0.0);
            prev.put(key, null);
            pq.add(new Node(0.0, from, lid));
        }

        Node end = null;
        while (!pq.isEmpty()) {
            Node n = pq.poll();
            String nkey = n.station + "|" + n.lineId;
            Double known = best.get(nkey);
            if (known == null || n.cost > known + 1e-6) continue;
            if (n.station.equals(to)) {
                end = n;
                break;
            }
            Map<String, List<Edge>> adj = lineAdj.get(n.lineId);
            if (adj != null) {
                List<Edge> edges = adj.get(n.station);
                if (edges != null) {
                    for (Edge e : edges) {
                        relax(best, prev, pq, e.to, n.lineId, n.cost + e.sec, nkey);
                    }
                }
            }
            StationInfo cur = stations.get(n.station);
            if (cur != null) {
                for (String other : cur.lineIds) {
                    if (other.equals(n.lineId)) continue;
                    Map<String, List<Edge>> oadj = lineAdj.get(other);
                    if (oadj == null || !oadj.containsKey(n.station)) continue;
                    relax(best, prev, pq, n.station, other, n.cost + TRANSFER_PENALTY_SEC, nkey);
                }
            }
        }
        if (end == null) return null;

        LinkedList<String[]> statePath = new LinkedList<>();
        String curKey = end.station + "|" + end.lineId;
        while (curKey != null) {
            int sep = curKey.lastIndexOf('|');
            statePath.addFirst(new String[]{curKey.substring(0, sep), curKey.substring(sep + 1)});
            curKey = prev.get(curKey);
        }

        RouteLeg cur = null;
        for (String[] st : statePath) {
            String station = st[0];
            String lid = st[1];
            LineInfo li = lines.get(lid);
            if (cur == null) {
                cur = newLeg(li, lid, station);
            } else if (!cur.lineId.equals(lid)) {
                finishLeg(cur, station);
                legs.add(cur);
                cur = newLeg(li, lid, station);
            } else {
                cur.stops.add(stopPoint(station, li));
                StationInfo si = stations.get(station);
                cur.toName = station;
                cur.toLat = si == null ? 0 : si.lat;
                cur.toLng = si == null ? 0 : si.lng;
            }
        }
        if (cur != null) {
            StationInfo si = stations.get(cur.toName);
            cur.toLat = si == null ? 0 : si.lat;
            cur.toLng = si == null ? 0 : si.lng;
            cur.dir = cur.toName + " 방면";
            legs.add(cur);
        }
        return legs;
    }

    /**
     * v2.5: 같은 노선(lineId) 안에서 from → to 구간의 정류장 목록을 SubwayData 그래프에서 다시 계산한다.
     * 1호선(구로 분기)처럼 한 노선이 여러 지선(branches)으로 이어진 경우도 노선 내부 간선만으로 탐색하므로
     * 신길 → 구로 → 병점 같은 구간을 정확히 양방향으로 구할 수 있다. 찾지 못하면 null.
     */
    public List<StopPoint> lineStopsBetween(String lineId, String from, String to) {
        if (lineId == null || lineId.isEmpty() || from == null || to == null
                || from.isEmpty() || to.isEmpty() || from.equals(to)) return null;
        LineInfo li = lines.get(lineId);
        Map<String, List<Edge>> adj = lineAdj.get(lineId);
        if (li == null || adj == null || !adj.containsKey(from) || !adj.containsKey(to)) return null;

        Map<String, Double> dist = new HashMap<>();
        Map<String, String> prev = new HashMap<>();
        PriorityQueue<Node> pq = new PriorityQueue<>(new Comparator<Node>() {
            @Override
            public int compare(Node a, Node b) {
                return Double.compare(a.cost, b.cost);
            }
        });
        dist.put(from, 0.0);
        prev.put(from, null);
        pq.add(new Node(0.0, from, lineId));
        while (!pq.isEmpty()) {
            Node n = pq.poll();
            Double known = dist.get(n.station);
            if (known == null || n.cost > known + 1e-6) continue;
            if (n.station.equals(to)) break;
            List<Edge> edges = adj.get(n.station);
            if (edges == null) continue;
            for (Edge e : edges) {
                double nc = n.cost + e.sec;
                Double old = dist.get(e.to);
                if (old == null || nc < old - 1e-6) {
                    dist.put(e.to, nc);
                    prev.put(e.to, n.station);
                    pq.add(new Node(nc, e.to, lineId));
                }
            }
        }
        if (!dist.containsKey(to)) return null;
        LinkedList<String> names = new LinkedList<>();
        String cur = to;
        int guard = 0;
        while (cur != null && guard++ < 500) {
            names.addFirst(cur);
            cur = prev.get(cur);
        }
        if (names.size() < 2 || !from.equals(names.getFirst()) || !to.equals(names.getLast())) return null;
        List<StopPoint> out = new ArrayList<>();
        for (String name : names) out.add(stopPoint(name, li));
        return out;
    }

    private RouteLeg newLeg(LineInfo li, String lid, String station) {
        RouteLeg leg = new RouteLeg();
        leg.type = RouteLeg.TYPE_SUBWAY;
        leg.lineId = lid;
        leg.lineName = li == null ? lid : li.name;
        leg.lineColor = li == null ? "#3D7BFF" : li.color;
        leg.subwayId = li == null ? 0 : li.subwayId;
        leg.apiLineName = li == null ? "" : li.apiName;
        leg.fromName = station;
        StationInfo si = stations.get(station);
        leg.fromLat = si == null ? 0 : si.lat;
        leg.fromLng = si == null ? 0 : si.lng;
        leg.toName = station;
        leg.toLat = leg.fromLat;
        leg.toLng = leg.fromLng;
        leg.stops.add(stopPoint(station, li));
        return leg;
    }

    private void finishLeg(RouteLeg leg, String alightStation) {
        StationInfo si = stations.get(alightStation);
        leg.toName = alightStation;
        leg.toLat = si == null ? 0 : si.lat;
        leg.toLng = si == null ? 0 : si.lng;
        leg.dir = alightStation + " 방면";
    }

    private void relax(Map<String, Double> best, Map<String, String> prev, PriorityQueue<Node> pq,
                       String station, String lineId, double cost, String fromKey) {
        String key = station + "|" + lineId;
        Double old = best.get(key);
        if (old == null || cost < old - 1e-6) {
            best.put(key, cost);
            prev.put(key, fromKey);
            pq.add(new Node(cost, station, lineId));
        }
    }

    public static double haversineMeters(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371000.0;
        double p1 = Math.toRadians(lat1);
        double p2 = Math.toRadians(lat2);
        double dp = Math.toRadians(lat2 - lat1);
        double dl = Math.toRadians(lng2 - lng1);
        double h = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 2 * r * Math.asin(Math.sqrt(h));
    }
}
