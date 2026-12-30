package com.mincheol.metrobusalarm;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * v2.4: layout/ · layout-sw600dp/ ↔ Java findViewById ID/타입 전수 정적 검증.
 *
 * 이 테스트는 Android 기기/에뮬레이터 없이 JVM에서 돌며, 실제로 실행 크래시를 일으켰던 유형의
 * 불일치를 자동으로 잡는다.
 *  1) Java가 findViewById(R.id.X)로 찾는 모든 ID가 실제 레이아웃(include 포함 평탄화)에 존재하는지
 *  2) MainActivity가 쓰는 ID가 접힘(layout/) · 펼침(layout-sw600dp/) 두 레이아웃 모두에 있는지
 *     (한쪽에만 있으면 null 가드가 코드에 있어야 하며, 허용 목록은 planPaneWrapper 하나뿐)
 *  3) 두 레이아웃에 모두 있는 ID는 뷰 타입이 서로 같은지
 *  4) findViewById 결과를 받는 필드/지역변수의 선언 타입이 실제 뷰 타입과 호환되는지(ClassCastException 방지)
 *  5) EdgeToEdge의 View.setTag 키가 앱 리소스 ID(R.id.*)인지 — View.generateViewId() 금지
 */
public class LayoutIdConsistencyTest {

    private static final String AND = "http://schemas.android.com/apk/res/android";

    /** 한쪽 레이아웃에만 있어도 되는 ID(코드에서 null 가드 확인됨). */
    private static final Set<String> ALLOWED_SINGLE_VARIANT = new HashSet<String>() {{
        add("planPaneWrapper"); // layout-sw600dp 전용 — MainActivity에서 null 체크 후 사용
    }};

    /** XML 태그(간단 이름) → 부모 클래스(간단 이름). 선언 타입이 뷰 타입과 호환되는지 판정한다. */
    private static final Map<String, String> PARENT = new HashMap<String, String>() {{
        put("LinearLayout", "ViewGroup");
        put("FrameLayout", "ViewGroup");
        put("ScrollView", "FrameLayout");
        put("HorizontalScrollView", "FrameLayout");
        put("RadioGroup", "LinearLayout");
        put("TextView", "View");
        put("Button", "TextView");
        put("EditText", "TextView");
        put("RadioButton", "Button");
        put("WebView", "ViewGroup");
        put("SwitchMaterial", "Button"); // SwitchCompat → CompoundButton → Button → TextView
        put("MetroMapView", "View");
        put("ViewGroup", "View");
    }};

    private static class ViewDef {
        final String tag;       // XML 태그 전체 이름
        final String simpleTag; // 간단 이름
        final String file;      // 이 뷰가 정의된 레이아웃 파일

        ViewDef(String tag, String file) {
            this.tag = tag;
            this.simpleTag = tag.contains(".") ? tag.substring(tag.lastIndexOf('.') + 1) : tag;
            this.file = file;
        }
    }

    private static File resDir() {
        for (String c : new String[]{"src/main/res", "app/src/main/res"}) {
            File f = new File(c);
            if (f.isDirectory()) return f;
        }
        throw new AssertionError("res 디렉터리를 찾지 못했습니다");
    }

    private static File javaDir() {
        for (String c : new String[]{"src/main/java/com/mincheol/metrobusalarm",
                "app/src/main/java/com/mincheol/metrobusalarm"}) {
            File f = new File(c);
            if (f.isDirectory()) return f;
        }
        throw new AssertionError("java 소스 디렉터리를 찾지 못했습니다");
    }

    private static String readText(File f) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
        String line;
        while ((line = br.readLine()) != null) sb.append(line).append('\n');
        br.close();
        return sb.toString();
    }

    private static String stripComments(String s) {
        String noBlock = s.replaceAll("(?s)/\\*.*?\\*/", " ");
        StringBuilder sb = new StringBuilder();
        for (String line : noBlock.split("\n", -1)) {
            int idx = line.indexOf("//");
            if (idx >= 0 && (idx == 0 || line.charAt(idx - 1) != ':')) {
                line = line.substring(0, idx);
            }
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** 레이아웃 XML 하나를 읽어 id → ViewDef 로 평탄화한다. <include>는 재귀적으로 펼친다. */
    private static void collect(File xml, String label, Map<String, ViewDef> out, Set<String> visiting) throws Exception {
        assertTrue("순환 include: " + label, visiting.add(label));
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(false);
        Document doc = dbf.newDocumentBuilder().parse(xml);
        NodeList all = doc.getElementsByTagName("*");
        List<Element> includes = new ArrayList<>();
        for (int i = 0; i < all.getLength(); i++) {
            Node n = all.item(i);
            if (!(n instanceof Element)) continue;
            Element el = (Element) n;
            if ("include".equals(el.getTagName())) {
                includes.add(el);
                continue;
            }
            String id = el.getAttributeNS(AND, "id");
            if (id == null || id.isEmpty()) id = el.getAttribute("android:id");
            if (id == null || id.isEmpty()) continue;
            String name = id.substring(id.indexOf('/') + 1);
            out.put(name, new ViewDef(el.getTagName(), label));
        }
        for (Element inc : includes) {
            String layout = inc.getAttribute("layout");
            if (layout == null || layout.isEmpty()) continue;
            String name = layout.substring(layout.indexOf('/') + 1);
            File incFile = new File(resDir(), "layout/" + name + ".xml");
            assertTrue("include 대상 레이아웃이 없습니다: " + layout, incFile.isFile());
            collect(incFile, "layout/" + name + ".xml", out, visiting);
        }
        visiting.remove(label);
    }

    private static Map<String, ViewDef> flatten(String relPath) throws Exception {
        File f = new File(resDir(), relPath);
        assertTrue("레이아웃 파일이 없습니다: " + relPath, f.isFile());
        Map<String, ViewDef> out = new LinkedHashMap<>();
        collect(f, relPath, out, new HashSet<String>());
        return out;
    }

    private static boolean assignable(String simpleTag, String declaredType) {
        if (declaredType == null) return true;
        if ("View".equals(declaredType)) return true;
        String t = simpleTag;
        while (t != null) {
            if (t.equals(declaredType)) return true;
            t = PARENT.get(t);
        }
        return false;
    }

    /** 소스에서 "필드명 → 선언 타입" 을 수집한다. (한 줄에 여러 개 선언하는 형태 포함) */
    private static Map<String, String> fieldTypes(String src) {
        Map<String, String> map = new HashMap<>();
        Pattern p = Pattern.compile("(?m)^\\s*(?:private|protected|public)\\s+(?:static\\s+)?(?:final\\s+)?([A-Z][A-Za-z0-9_]*)\\s+([A-Za-z0-9_,\\s]+);");
        Matcher m = p.matcher(src);
        while (m.find()) {
            String type = m.group(1);
            for (String name : m.group(2).split(",")) {
                String n = name.trim();
                if (!n.isEmpty()) map.put(n, type);
            }
        }
        return map;
    }

    private static String localType(String src, String var) {
        Pattern p = Pattern.compile("(?:final\\s+)?([A-Z][A-Za-z0-9_]*)\\s+" + Pattern.quote(var) + "\\s*=");
        Matcher m = p.matcher(src);
        return m.find() ? m.group(1) : null;
    }

    private static void check(String javaFileName, Map<String, ViewDef> primary,
                              Map<String, ViewDef> secondary, String secondaryLabel) throws Exception {
        File jf = new File(javaDir(), javaFileName);
        assertTrue("소스 파일이 없습니다: " + javaFileName, jf.isFile());
        String src = stripComments(readText(jf));
        Map<String, String> fields = fieldTypes(src);

        // 1) 할당형: field = findViewById(R.id.X);  /  Type local = findViewById(R.id.X);
        Pattern assign = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*findViewById\\(R\\.id\\.([A-Za-z0-9_]+)\\)\\s*;");
        Matcher m = assign.matcher(src);
        int checked = 0;
        while (m.find()) {
            String lhs = m.group(1);
            String id = m.group(2);
            String declared = fields.containsKey(lhs) ? fields.get(lhs) : localType(src, lhs);
            ViewDef v = primary.get(id);
            if (v == null && secondary != null && ALLOWED_SINGLE_VARIANT.contains(id)) {
                v = secondary.get(id); // 한쪽 레이아웃 전용으로 허용된 ID (null 가드 확인됨)
            }
            assertNotNull(javaFileName + ": R.id." + id + " 가 레이아웃에 없습니다", v);
            if (declared != null) {
                assertTrue(javaFileName + ": " + lhs + "(" + declared + ") = findViewById(R.id." + id
                                + ") 인데 실제 뷰는 " + v.tag + " (" + v.file + ") — ClassCastException 위험",
                        assignable(v.simpleTag, declared));
            }
            if (secondary != null) {
                ViewDef v2 = secondary.get(id);
                if (primary.get(id) == null || v2 == null) {
                    assertTrue(javaFileName + ": R.id." + id + " 가 " + secondaryLabel + " 레이아웃에 없습니다(한쪽 누락 → NPE 위험). "
                                    + "null 가드가 필요하면 ALLOWED_SINGLE_VARIANT에 근거와 함께 추가하세요",
                            ALLOWED_SINGLE_VARIANT.contains(id));
                } else {
                    assertEquals(javaFileName + ": R.id." + id + " 타입이 두 레이아웃에서 다릅니다",
                            v.tag, v2.tag);
                }
            }
            checked++;
        }
        assertTrue(javaFileName + ": findViewById 할당을 하나도 찾지 못했습니다", checked > 0);

        // 2) 비할당형: findViewById(R.id.X).setOnClickListener(...) / 헬퍼 인자
        Pattern any = Pattern.compile("findViewById\\(R\\.id\\.([A-Za-z0-9_]+)\\)(?!\\s*;)");
        Matcher a = any.matcher(src);
        while (a.find()) {
            String id = a.group(1);
            boolean inPrimary = primary.get(id) != null;
            boolean inSecondary = secondary != null && secondary.get(id) != null;
            assertTrue(javaFileName + ": R.id." + id + " 가 레이아웃에 없습니다", inPrimary || inSecondary);
            if (secondary != null && !(inPrimary && inSecondary)) {
                assertTrue(javaFileName + ": R.id." + id + " 가 " + secondaryLabel + " 레이아웃에 없습니다",
                        ALLOWED_SINGLE_VARIANT.contains(id));
            }
        }
    }

    @Test
    public void mainActivityIdsExistInBothVariants_withCompatibleTypes() throws Exception {
        Map<String, ViewDef> portrait = flatten("layout/activity_main.xml");
        Map<String, ViewDef> wide = flatten("layout-sw600dp/activity_main.xml");
        check("MainActivity.java", portrait, wide, "layout-sw600dp/");

        // 두 레이아웃에 모두 있는 모든 ID는 뷰 타입이 같아야 한다
        for (Map.Entry<String, ViewDef> e : portrait.entrySet()) {
            ViewDef w = wide.get(e.getKey());
            if (w != null) {
                assertEquals("두 레이아웃에서 R.id." + e.getKey() + " 타입 불일치: "
                        + e.getValue().tag + " vs " + w.tag, e.getValue().tag, w.tag);
            }
        }

        // 대표 ID들이 실제로 두 레이아웃 모두에 있는지(회귀 방지)
        String[] mustInBoth = {
                "mainRoot", "headerBar", "headerTitle", "headerSubtitle", "tabBar",
                "activeBanner", "bannerFull", "bannerCompact", "bannerBadge", "bannerTitle",
                "bannerStatus", "bannerEta", "bannerMatch", "bannerCompactBadge", "bannerCompactText",
                "bannerCompactDismiss", "bannerCompactStop", "bannerDismiss", "bannerNext", "bannerStop",
                "tabSubway", "tabBus", "tabPlan", "tabTrain", "tabContent",
                "subwayPanel", "busPanel", "planPanel", "trainPanel",
                "trainPosText", "trainSummaryDetail", "trainSelectedStation", "trainSummaryCard",
                "trainChipsScroll", "trainControlRow", "trainFilterChips", "mapContainer", "metroMap",
                "fullscreenBar", "fullscreenBarText", "fullscreenCloseBtn",
                "trainFocusBtn", "trainFitBtn", "trainFullscreenBtn", "trainContent",
                "busMapBtn", "busNearbyBtn", "busSearchStopBtn", "busManualBtn", "busStatus", "busKeyNotice",
                "draftEmpty", "draftLegsBox", "favEmpty", "favoritesBox",
                "planStartBtn", "planSaveBtn", "planClearBtn"
        };
        for (String id : mustInBoth) {
            assertNotNull("layout/ 에 R.id." + id + " 누락", portrait.get(id));
            assertNotNull("layout-sw600dp/ 에 R.id." + id + " 누락", wide.get(id));
        }
    }

    @Test
    public void planPaneWrapper_isWideOnly_andNullGuarded() throws Exception {
        Map<String, ViewDef> portrait = flatten("layout/activity_main.xml");
        Map<String, ViewDef> wide = flatten("layout-sw600dp/activity_main.xml");
        assertEquals("planPaneWrapper는 layout-sw600dp 전용이어야 한다", null, portrait.get("planPaneWrapper"));
        assertNotNull(wide.get("planPaneWrapper"));
        String main = stripComments(readText(new File(javaDir(), "MainActivity.java")));
        assertTrue("planPaneWrapper는 반드시 null 가드 후 사용", main.contains("planPaneWrapper != null"));
    }

    @Test
    public void busMapAndSettingsActivities_matchTheirLayouts() throws Exception {
        check("BusMapActivity.java", flatten("layout/activity_bus_map.xml"), null, null);
        check("SettingsActivity.java", flatten("layout/activity_settings.xml"), null, null);
    }

    @Test
    public void edgeToEdgeTagKey_isAppResourceId_notGeneratedViewId() throws Exception {
        String edge = stripComments(readText(new File(javaDir(), "EdgeToEdge.java")));
        assertTrue("v2.3 실행 크래시 원인: View.generateViewId()를 setTag 키로 쓰면 IllegalArgumentException이 난다",
                !edge.contains("generateViewId"));
        assertTrue("View.setTag(int, Object) 키는 앱 리소스 ID(R.id.*)여야 한다",
                edge.contains("BASE_TAG = R.id."));
        // res/values/ids.xml 에 실제로 선언되어 있는지
        File ids = new File(resDir(), "values/ids.xml");
        assertTrue("res/values/ids.xml 이 없습니다", ids.isFile());
        String idsXml = readText(ids);
        String keyName = null;
        Matcher m = Pattern.compile("BASE_TAG\\s*=\\s*R\\.id\\.([A-Za-z0-9_]+)").matcher(edge);
        if (m.find()) keyName = m.group(1);
        assertNotNull("EdgeToEdge BASE_TAG 키를 찾지 못했습니다", keyName);
        assertTrue("ids.xml에 " + keyName + " 선언이 없습니다", idsXml.contains("name=\"" + keyName + "\""));
        // 같은 키를 레이아웃의 @+id 로 새로 만들면 리소스 ID가 겹칠 수 있으므로 금지
        File layoutDir = new File(resDir(), "layout");
        for (File f : layoutDir.listFiles()) {
            if (!f.getName().endsWith(".xml")) continue;
            assertTrue("레이아웃에 태그 키와 같은 @+id/" + keyName + " 가 있습니다: " + f.getName(),
                    !readText(f).contains("@+id/" + keyName));
        }
    }
}
