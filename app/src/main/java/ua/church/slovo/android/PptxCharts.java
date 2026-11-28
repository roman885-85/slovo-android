package ua.church.slovo.android;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static ua.church.slovo.android.Pptx.attr;
import static ua.church.slovo.android.Pptx.child;
import static ua.church.slovo.android.Pptx.children;
import static ua.church.slovo.android.Pptx.desc;
import static ua.church.slovo.android.Pptx.local;

/// Діаграми PowerPoint (`ppt/charts/chartN.xml`): стовпці, смуги, лінії, області, кругова, кільцева й точкова.
///
/// Дані беремо з кешу в самому файлі (`c:numCache`, `c:strCache`) — вбудованої книги Excel відкривати не треба й не
/// можна. Розкладка наша: PowerPoint сам розставляє підписи й поля під шрифти, яких тут немає, тому збігу піксель у
/// піксель не буде — збігаються дані, кольори, порядок, шкала осі й місця елементів. Усе складається з тих самих
/// фігур, що й решта слайда (`PptxGraphics.Builder`). Ті самі числа й правила — у «Слові» для Mac (`PPTXCharts.swift`)
/// і Windows (`PPTXCharts.cs`).
final class PptxCharts {

    private PptxCharts() { }

    static final class Labels {
        boolean value, percent, category, series;
        String position;
        Double size;
        Integer color;
        boolean bold;
        String format;
        boolean deleted;
        /// Роздільник частин підпису (`c:separator`); без нього — «; », як в українському Office.
        String separator = "; ";

        boolean any() { return !deleted && (value || percent || category || series); }
    }

    static final class Series {
        int index;
        String name = "";
        List<String> categories = new ArrayList<>();
        List<Double> values = new ArrayList<>();
        List<Double> xValues = new ArrayList<>();
        Integer fill;
        boolean noFill;
        Integer line;
        boolean noLine;
        Double lineWidth;
        final Map<Integer, Integer> pointFills = new HashMap<>();
        String marker;          // null — не задано (авто), "none" — без маркера
        double markerSize = 5;
        Integer markerFill;
        boolean smooth;
        Labels labels;
        String format = "General";
    }

    static final class Group {
        String kind = "bar";    // bar, line, area, pie, doughnut, scatter
        boolean horizontal;
        String grouping = "standard";
        List<Series> series = new ArrayList<>();
        double gap = 150, overlap = 0;
        List<Integer> axes = new ArrayList<>();
        boolean markers, varyColors;
        double hole = 50, firstAngle = 0;
        Labels labels;

        boolean stacked() { return grouping.equals("stacked") || grouping.equals("percentStacked"); }
    }

    static final class Axis {
        int id;
        boolean isCategory = true, deleted;
        String position = "b";
        boolean reversed;
        Double min, max, major;
        boolean gridlines;
        Integer gridColor;
        double gridWidth = 9525;
        Integer lineColor;
        double lineWidth = 9525;
        boolean lineVisible;
        /// Чи є в осі своє оформлення (`c:spPr`): без нього PowerPoint малює лінію горизонтальної осі точкової діаграми.
        boolean hasShapeProperties;
        String format;
        boolean sourceLinked = true;
        String title;
        Double titleSize, labelSize;
        Integer labelColor;
        boolean labelsHidden, labelsLow;
        int crossAx;
        String crossBetween = "between";
    }

    static final class Scale {
        final double min, max, step;
        final List<Double> ticks;

        Scale(double min, double max, double step, List<Double> ticks) {
            this.min = min;
            this.max = max;
            this.step = step;
            this.ticks = ticks;
        }

        double fraction(double value) { return max > min ? (value - min) / (max - min) : 0; }
    }

    static final class TextProps {
        Double size;
        Boolean bold;
        Integer color;
        String font;
    }

    /// Прямокутник у EMU від кута кадра.
    static final class Box {
        final double x, y, w, h;

        Box(double x, double y, double w, double h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        double maxX() { return x + w; }
        double maxY() { return y + h; }
        double midX() { return x + w / 2; }
        double midY() { return y + h / 2; }
    }

    // MARK: - Числа

    private static String general(double number) {
        if (number == Math.rint(number) && Math.abs(number) < 1e15) return String.format(Locale.ROOT, "%.0f", number);
        String text = String.format(Locale.ROOT, "%.10g", number);
        if (text.contains("e")) return text;
        if (text.contains(".")) {
            while (text.endsWith("0")) text = text.substring(0, text.length() - 1);
            if (text.endsWith(".")) text = text.substring(0, text.length() - 1);
        }
        return text;
    }

    /// Число за кодом формату Excel: `General`, `0.00`, `#,##0`, `0%`, `0" шт."`. Дат і умов у квадратних дужках немає.
    static String formatNumber(double value, String rawCode) {
        String code = rawCode == null || rawCode.isEmpty() ? "General" : rawCode;
        if (code.equals("General") || code.toLowerCase(Locale.ROOT).equals("standard")) return general(value);
        // Секції: `додатні;від'ємні;нуль`.
        String[] sections = code.split(";", -1);
        String section = sections[0];
        double number = value;
        String minus = "";
        if (value < 0) {
            if (sections.length > 1) { section = sections[1]; number = -value; } else { number = -value; minus = "-"; }
        } else if (value == 0 && sections.length > 2) section = sections[2];
        // Розбираємо: літерали (в лапках, після `\`, символи валюти), цифрова частина (`0#?,.`) і `%`.
        StringBuilder prefix = new StringBuilder(), suffix = new StringBuilder(), core = new StringBuilder();
        boolean percent = false, quoted = false, escaped = false, coreStarted = false, coreEnded = false;
        String bracket = null;
        for (int i = 0; i < section.length(); i++) {
            char ch = section.charAt(i);
            // `[$₴-422]` — грошова одиниця (лишаємо знак), решта в квадратних дужках (колір, умова) ігнорується.
            if (bracket != null) {
                if (ch == ']') {
                    if (bracket.startsWith("$")) {
                        String rest = bracket.substring(1);
                        int dash = rest.indexOf('-');
                        String symbol = dash >= 0 ? rest.substring(0, dash) : rest;
                        if (coreStarted) { suffix.append(symbol); coreEnded = true; } else prefix.append(symbol);
                    }
                    bracket = null;
                } else bracket = bracket + ch;
                continue;
            }
            if (ch == '[' && !quoted && !escaped) { bracket = ""; continue; }
            if (escaped) {
                if (coreEnded || coreStarted && core.length() > 0) suffix.append(ch); else prefix.append(ch);
                escaped = false;
                continue;
            }
            if (ch == '\\') { escaped = true; continue; }
            if (ch == '"') { quoted = !quoted; continue; }
            if (quoted) {
                if (coreStarted) { suffix.append(ch); coreEnded = true; } else prefix.append(ch);
                continue;
            }
            switch (ch) {
                case '0': case '#': case '?': case '.': case ',':
                    if (coreEnded) suffix.append(ch); else { core.append(ch); coreStarted = true; }
                    break;
                case '%':
                    percent = true;
                    if (coreStarted) { suffix.append('%'); coreEnded = true; } else prefix.append('%');
                    break;
                case '_': case '*':
                    break;
                default:
                    if (coreStarted) { coreEnded = true; suffix.append(ch); } else prefix.append(ch);
                    break;
            }
        }
        if (core.length() == 0) return minus + prefix + general(number) + suffix;
        if (percent) number *= 100;
        String coreText = core.toString();
        int decimals = 0, optional = 0;
        if (coreText.contains(".")) {
            String after = coreText.substring(coreText.lastIndexOf('.') + 1);
            for (char ch : after.toCharArray()) {
                if (ch == '0' || ch == '#' || ch == '?') decimals++;
                if (ch == '#') optional++;
            }
        }
        String text = String.format(Locale.ROOT, "%." + decimals + "f", number);
        if (optional > 0 && text.contains(".")) {
            int removable = optional;
            while (removable > 0 && text.endsWith("0")) { text = text.substring(0, text.length() - 1); removable--; }
            if (text.endsWith(".")) text = text.substring(0, text.length() - 1);
        }
        if (coreText.contains(",")) {
            int dot = text.indexOf('.');
            String whole = dot >= 0 ? text.substring(0, dot) : text, fraction = dot >= 0 ? text.substring(dot) : "";
            StringBuilder grouped = new StringBuilder();
            while (whole.length() > 3) {
                grouped.insert(0, "," + whole.substring(whole.length() - 3));
                whole = whole.substring(0, whole.length() - 3);
            }
            text = whole + grouped + fraction;
        }
        return minus + prefix + text + suffix;
    }

    /// Рядки через роздільник (String.join — лише з Android 8, а програма працює з 5.0).
    static String join(String separator, List<String> parts) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.size(); i++) {
            if (i > 0) out.append(separator);
            out.append(parts.get(i));
        }
        return out.toString();
    }

    // MARK: - Розбір

    private static Integer chartColor(Pptx doc, Element properties, String name) {
        Element solid = child(properties, name);
        return solid == null ? null : doc.colorOf(solid, null);
    }

    /// Заливка з `c:spPr`: {колір, «без заливки»}; перехід кольору → перша зупинка.
    private static Object[] chartFill(Pptx doc, Element shapeProperties) {
        if (shapeProperties == null) return new Object[] {null, false};
        if (child(shapeProperties, "noFill") != null) return new Object[] {null, true};
        Integer color = chartColor(doc, shapeProperties, "solidFill");
        if (color != null) return new Object[] {color, false};
        Pptx.Fill gradient = doc.gradient(child(shapeProperties, "gradFill"), null);
        if (gradient != null) return new Object[] {gradient.kind == Pptx.FILL_GRADIENT ? gradient.colors[0] : gradient.color, false};
        return new Object[] {null, false};
    }

    private static Integer fillColor(Pptx doc, Element shapeProperties) { return (Integer) chartFill(doc, shapeProperties)[0]; }

    /// Лінія з `c:spPr`: {колір, «без лінії», товщина}.
    private static Object[] chartLine(Pptx doc, Element shapeProperties) {
        Element line = child(shapeProperties, "ln");
        if (line == null) return new Object[] {null, false, null};
        Double width = attr(line, "w") == null ? null : parse(attr(line, "w"));
        if (child(line, "noFill") != null) return new Object[] {null, true, width};
        return new Object[] {chartColor(doc, line, "solidFill"), false, width};
    }

    private static Integer lineColor(Pptx doc, Element shapeProperties) { return (Integer) chartLine(doc, shapeProperties)[0]; }

    private static Double parse(String text) {
        if (text == null) return null;
        try {
            return Double.parseDouble(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer parseInt(String text) {
        if (text == null) return null;
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String resolvedFont(Pptx doc, String name) {
        if (name == null || !name.startsWith("+")) return name;
        return name.startsWith("+mj") ? doc.majorFont : doc.minorFont;
    }

    private static TextProps chartText(Pptx doc, Element holder) {
        TextProps result = new TextProps();
        if (holder == null) return result;
        Element properties = desc(holder, "defRPr");
        if (properties == null) properties = desc(holder, "rPr");
        if (properties == null) return result;
        Double size = parse(attr(properties, "sz"));
        result.size = size == null ? null : size / 100;
        if (attr(properties, "b") != null) result.bold = "1".equals(attr(properties, "b")) || "true".equals(attr(properties, "b"));
        result.color = chartColor(doc, properties, "solidFill");
        String latin = attr(child(properties, "latin"), "typeface");
        if (latin != null && !latin.isEmpty()) result.font = resolvedFont(doc, latin);
        return result;
    }

    /// Текст `c:tx/c:rich`: абзаци через пробіл; перший `rPr` дає кегль, товщину й колір. {текст, TextProps} або null.
    private static Object[] richText(Pptx doc, Element holder) {
        Element rich = desc(holder, "rich");
        if (rich == null) return null;
        List<String> lines = new ArrayList<>();
        TextProps props = chartText(doc, rich);
        for (Element paragraph : children(rich, "p")) {
            StringBuilder line = new StringBuilder();
            for (Element run : children(paragraph, null)) {
                if (!local(run).equals("r") && !local(run).equals("fld")) continue;
                Element t = child(run, "t");
                if (t != null) line.append(t.getTextContent());
                Element rPr = child(run, "rPr");
                if (rPr != null) {
                    Double size = parse(attr(rPr, "sz"));
                    if (size != null) props.size = size / 100;
                    if (attr(rPr, "b") != null) props.bold = "1".equals(attr(rPr, "b")) || "true".equals(attr(rPr, "b"));
                    Integer color = chartColor(doc, rPr, "solidFill");
                    if (color != null) props.color = color;
                }
            }
            if (line.length() > 0) lines.add(line.toString());
        }
        if (lines.isEmpty()) return null;
        return new Object[] {join(" ", lines), props};
    }

    /// Кеш значень: {точки, кількість, код формату}.
    private static final class Cache {
        final Map<Integer, String> points = new HashMap<>();
        int count;
        String format;
    }

    private static Cache cache(Element holder) {
        Cache result = new Cache();
        if (holder == null) return result;
        Element node = desc(holder, "strCache");
        if (node == null) node = desc(holder, "numCache");
        if (node == null) node = desc(holder, "lvl");
        if (node == null) {
            // `c:tx/c:v` — текст без посилання.
            Element value = child(holder, "v");
            if (value != null) {
                result.points.put(0, value.getTextContent());
                result.count = 1;
            }
            return result;
        }
        int maxIndex = -1;
        for (Element point : children(node, "pt")) {
            Integer index = parseInt(attr(point, "idx"));
            if (index == null) continue;
            Element v = child(point, "v");
            result.points.put(index, v == null ? "" : v.getTextContent());
            maxIndex = Math.max(maxIndex, index);
        }
        Integer count = parseInt(attr(child(node, "ptCount"), "val"));
        result.count = Math.max(count == null ? maxIndex + 1 : count, maxIndex + 1);
        Element format = child(node, "formatCode");
        result.format = format == null ? null : format.getTextContent();
        return result;
    }

    private static Labels readLabels(Pptx doc, Element element) {
        if (element == null) return null;
        Labels labels = new Labels();
        labels.deleted = on(element, "delete");
        labels.value = on(element, "showVal");
        labels.percent = on(element, "showPercent");
        labels.category = on(element, "showCatName");
        labels.series = on(element, "showSerName");
        labels.position = attr(child(element, "dLblPos"), "val");
        TextProps props = chartText(doc, child(element, "txPr"));
        labels.size = props.size;
        labels.color = props.color;
        labels.bold = props.bold != null && props.bold;
        Element format = child(element, "numFmt");
        if (format != null && !"1".equals(attr(format, "sourceLinked"))) labels.format = attr(format, "formatCode");
        Element separator = child(element, "separator");
        if (separator != null && !separator.getTextContent().isEmpty()) labels.separator = separator.getTextContent();
        return labels;
    }

    private static boolean on(Element element, String name) {
        Element node = child(element, name);
        if (node == null) return false;
        String value = attr(node, "val") == null ? "1" : attr(node, "val");
        return value.equals("1") || value.equals("true");
    }

    private static Series readSeries(Pptx doc, Element element, String kind) {
        Series series = new Series();
        Integer index = parseInt(attr(child(element, "idx"), "val"));
        series.index = index == null ? 0 : index;
        Element tx = child(element, "tx");
        if (tx != null) {
            String name = cache(tx).points.get(0);
            series.name = name == null ? "" : name;
        }
        Element catHolder = child(element, "cat") != null ? child(element, "cat") : child(element, "xVal");
        Cache categories = cache(catHolder);
        boolean numeric = catHolder != null && desc(catHolder, "numCache") != null;
        for (int i = 0; i < categories.count; i++) {
            String raw = categories.points.get(i) == null ? "" : categories.points.get(i);
            Double number = numeric ? parse(raw) : null;
            series.categories.add(number != null ? formatNumber(number, categories.format) : raw);
        }
        Cache values = cache(child(element, "val") != null ? child(element, "val") : child(element, "yVal"));
        for (int i = 0; i < values.count; i++) series.values.add(parse(values.points.get(i)));
        series.format = values.format == null ? "General" : values.format;
        if (kind.equals("scatter")) {
            Cache xs = cache(child(element, "xVal"));
            for (int i = 0; i < xs.count; i++) series.xValues.add(parse(xs.points.get(i)));
        }
        Element shapeProperties = child(element, "spPr");
        Object[] fill = chartFill(doc, shapeProperties);
        series.fill = (Integer) fill[0];
        series.noFill = (Boolean) fill[1];
        Object[] line = chartLine(doc, shapeProperties);
        series.line = (Integer) line[0];
        series.noLine = (Boolean) line[1];
        series.lineWidth = (Double) line[2];
        for (Element point : children(element, "dPt")) {
            Integer at = parseInt(attr(child(point, "idx"), "val"));
            if (at == null) continue;
            Integer color = fillColor(doc, child(point, "spPr"));
            if (color == null) color = lineColor(doc, child(point, "spPr"));
            if (color != null) series.pointFills.put(at, color);
        }
        Element marker = child(element, "marker");
        if (marker != null) {
            series.marker = attr(child(marker, "symbol"), "val");
            Double size = parse(attr(child(marker, "size"), "val"));
            if (size != null) series.markerSize = size;
            series.markerFill = fillColor(doc, child(marker, "spPr"));
            if (series.markerFill == null) series.markerFill = lineColor(doc, child(marker, "spPr"));
        }
        Element smooth = child(element, "smooth");
        if (smooth != null) series.smooth = !"0".equals(attr(smooth, "val") == null ? "1" : attr(smooth, "val"));
        series.labels = readLabels(doc, child(element, "dLbls"));
        return series;
    }

    private static List<Group> readGroups(Pptx doc, Element plot) {
        List<Group> groups = new ArrayList<>();
        for (Element element : children(plot, null)) {
            String name = local(element);
            if (!name.endsWith("Chart")) continue;
            Group group = new Group();
            switch (name) {
                case "barChart": case "bar3DChart": group.kind = "bar"; break;
                case "lineChart": case "line3DChart": case "stockChart": group.kind = "line"; break;
                case "areaChart": case "area3DChart": group.kind = "area"; break;
                case "pieChart": case "pie3DChart": case "ofPieChart": group.kind = "pie"; break;
                case "doughnutChart": group.kind = "doughnut"; break;
                case "scatterChart": case "bubbleChart": group.kind = "scatter"; break;
                default: continue;
            }
            group.horizontal = "bar".equals(attr(child(element, "barDir"), "val"));
            String grouping = attr(child(element, "grouping"), "val");
            group.grouping = grouping != null ? grouping : group.kind.equals("bar") ? "clustered" : "standard";
            Double gap = parse(attr(child(element, "gapWidth"), "val")), overlap = parse(attr(child(element, "overlap"), "val"));
            group.gap = gap == null ? 150 : gap;
            group.overlap = overlap == null ? 0 : overlap;
            for (Element axis : children(element, "axId")) {
                Integer id = parseInt(attr(axis, "val"));
                if (id != null) group.axes.add(id);
            }
            Element marker = child(element, "marker");
            group.markers = !"0".equals(attr(marker, "val") == null ? "0" : attr(marker, "val"));
            Element vary = child(element, "varyColors");
            group.varyColors = vary != null ? !"0".equals(attr(vary, "val") == null ? "1" : attr(vary, "val")) : group.kind.equals("pie") || group.kind.equals("doughnut");
            Double hole = parse(attr(child(element, "holeSize"), "val")), first = parse(attr(child(element, "firstSliceAng"), "val"));
            group.hole = hole == null ? 50 : hole;
            group.firstAngle = first == null ? 0 : first;
            group.labels = readLabels(doc, child(element, "dLbls"));
            for (Element ser : children(element, "ser")) group.series.add(readSeries(doc, ser, group.kind));
            if (group.stacked()) group.overlap = 100;
            groups.add(group);
        }
        return groups;
    }

    private static Map<Integer, Axis> readAxes(Pptx doc, Element plot) {
        Map<Integer, Axis> axes = new HashMap<>();
        for (Element element : children(plot, null)) {
            String name = local(element);
            if (!name.equals("catAx") && !name.equals("dateAx") && !name.equals("valAx") && !name.equals("serAx")) continue;
            Axis axis = new Axis();
            Integer id = parseInt(attr(child(element, "axId"), "val"));
            axis.id = id == null ? 0 : id;
            axis.isCategory = !name.equals("valAx");
            axis.deleted = "1".equals(attr(child(element, "delete"), "val"));
            String position = attr(child(element, "axPos"), "val");
            axis.position = position != null ? position : axis.isCategory ? "b" : "l";
            Element scaling = child(element, "scaling");
            axis.reversed = "maxMin".equals(attr(child(scaling, "orientation"), "val"));
            axis.min = parse(attr(child(scaling, "min"), "val"));
            axis.max = parse(attr(child(scaling, "max"), "val"));
            axis.major = parse(attr(child(element, "majorUnit"), "val"));
            Element grid = child(element, "majorGridlines");
            if (grid != null) {
                axis.gridlines = true;
                Object[] line = chartLine(doc, child(grid, "spPr"));
                axis.gridColor = (Integer) line[0];
                if (line[2] != null) axis.gridWidth = (Double) line[2];
                if ((Boolean) line[1]) axis.gridlines = false;
            }
            Element shapeProperties = child(element, "spPr");
            if (shapeProperties != null) {
                axis.hasShapeProperties = true;
                Object[] line = chartLine(doc, shapeProperties);
                axis.lineVisible = !(Boolean) line[1] && line[0] != null;
                axis.lineColor = (Integer) line[0];
                if (line[2] != null) axis.lineWidth = (Double) line[2];
            } else {
                // Без свого оформлення PowerPoint малює вісь категорій тонкою лінією.
                axis.lineVisible = axis.isCategory;
            }
            Element format = child(element, "numFmt");
            if (format != null) {
                axis.format = attr(format, "formatCode");
                axis.sourceLinked = "1".equals(attr(format, "sourceLinked"));
            }
            Element title = child(element, "title");
            Object[] rich = title == null ? null : richText(doc, title);
            if (rich != null) {
                axis.title = (String) rich[0];
                axis.titleSize = ((TextProps) rich[1]).size;
            }
            TextProps props = chartText(doc, child(element, "txPr"));
            axis.labelSize = props.size;
            axis.labelColor = props.color;
            String labelPosition = attr(child(element, "tickLblPos"), "val");
            axis.labelsHidden = "none".equals(labelPosition);
            axis.labelsLow = "low".equals(labelPosition);
            Integer cross = parseInt(attr(child(element, "crossAx"), "val"));
            axis.crossAx = cross == null ? 0 : cross;
            String between = attr(child(element, "crossBetween"), "val");
            axis.crossBetween = between == null ? "between" : between;
            axes.put(axis.id, axis);
        }
        return axes;
    }

    // MARK: - Вхід

    static void build(Pptx doc, String part, PptxGraphics.Builder b) {
        Element root = doc.xml(part);
        Element chart = child(root, "chart");
        Element plot = child(chart, "plotArea");
        if (plot == null) return;
        List<Group> groups = readGroups(doc, plot);
        if (groups.isEmpty()) return;
        Painter painter = new Painter(doc, b, groups, readAxes(doc, plot));
        TextProps baseProps = chartText(doc, child(root, "txPr"));
        painter.baseSize = baseProps.size == null ? 18 : baseProps.size;
        painter.baseColor = baseProps.color == null ? 0xFF000000 : baseProps.color;
        painter.font = baseProps.font != null ? baseProps.font : doc.minorFont;

        // Область діаграми.
        Integer areaFill = fillColor(doc, child(root, "spPr"));
        Object[] areaLine = chartLine(doc, child(root, "spPr"));
        b.rect(0, 0, b.width, b.height, areaFill, (Integer) areaLine[0], areaLine[2] == null ? 9525 : (Double) areaLine[2], Pptx.RECT);
        Integer plotFill = fillColor(doc, child(plot, "spPr"));

        // Заголовок: свій текст; порожній `c:title` — назва єдиного ряду (так робить PowerPoint).
        Element title = child(chart, "title");
        if (title != null) {
            Object[] rich = richText(doc, title);
            String single = groups.size() == 1 && groups.get(0).series.size() == 1 ? groups.get(0).series.get(0).name : "";
            String text = rich != null ? (String) rich[0] : single;
            if (!text.isEmpty()) {
                TextProps props = rich == null ? new TextProps() : (TextProps) rich[1];
                painter.title = text;
                painter.titleSize = props.size != null ? props.size : painter.baseSize * 1.2;
                painter.titleBold = props.bold != null && props.bold;
                painter.titleColor = props.color != null ? props.color : painter.baseColor;
            }
        }
        Element legend = child(chart, "legend");
        if (legend != null) {
            String position = attr(child(legend, "legendPos"), "val");
            painter.legendPosition = position == null ? "r" : position;
            TextProps props = chartText(doc, child(legend, "txPr"));
            painter.legendSize = props.size != null ? props.size : painter.baseSize;
            painter.legendColor = props.color != null ? props.color : painter.baseColor;
            painter.hasLegend = true;
        }
        Element manual = child(child(plot, "layout"), "manualLayout");
        if (manual != null) {
            Double x = parse(attr(child(manual, "x"), "val")), y = parse(attr(child(manual, "y"), "val")),
                w = parse(attr(child(manual, "w"), "val")), h = parse(attr(child(manual, "h"), "val"));
            if (x != null && y != null && w != null && h != null && w > 0 && h > 0) {
                painter.manualPlot = new Box(x * b.width, y * b.height, w * b.width, h * b.height);
                painter.manualIsInner = !"outer".equals(attr(child(manual, "layoutTarget"), "val"));
            }
        }
        painter.plotFill = plotFill;
        painter.paint();
    }

    // MARK: - Малювання

    private static final class LegendEntry {
        final String name;
        final int color;
        final boolean line;
        final String marker;

        LegendEntry(String name, int color, boolean line, String marker) {
            this.name = name;
            this.color = color;
            this.line = line;
            this.marker = marker;
        }
    }

    private static final class Painter {
        final Pptx doc;
        final PptxGraphics.Builder builder;
        final List<Group> groups;
        final Map<Integer, Axis> axes;
        double baseSize = 18;
        int baseColor = 0xFF000000;
        String font;
        String title;
        double titleSize = 18;
        boolean titleBold;
        int titleColor = 0xFF000000;
        boolean hasLegend;
        String legendPosition = "r";
        double legendSize = 18;
        int legendColor = 0xFF000000;
        Box manualPlot;
        boolean manualIsInner = true;
        Integer plotFill;

        Painter(Pptx doc, PptxGraphics.Builder builder, List<Group> groups, Map<Integer, Axis> axes) {
            this.doc = doc;
            this.builder = builder;
            this.groups = groups;
            this.axes = axes;
        }

        double pt() { return builder.pt(); }

        double width(String text, double points) { return text.length() * points * pt() * 0.55; }

        static int gray(double value) {
            int v = (int) Math.round(value * 255);
            return 0xFF000000 | (v << 16) | (v << 8) | v;
        }

        void text(String string, Box r, double points, int color, boolean bold, String alignment, String anchor, double rotation) {
            builder.label(string, r.x, r.y, r.w, r.h, points, color, bold, alignment, anchor, rotation, font);
        }

        void text(String string, Box r, double points, int color) { text(string, r, points, color, false, "center", "center", 0); }

        // MARK: Розкладка

        void paint() {
            double pad = 0.4 * baseSize * pt();
            Box region = new Box(pad, pad, builder.width - 2 * pad, builder.height - 2 * pad);

            if (title != null) {
                double height = titleSize * pt() * 1.35;
                text(title, new Box(region.x, region.y, region.w, height), titleSize, titleColor, titleBold, "center", "center", 0);
                double used = height + 0.35 * baseSize * pt();
                region = new Box(region.x, region.y + used, region.w, region.h - used);
            }

            List<LegendEntry> entries = legendEntries();
            Box legendRect = null;
            if (hasLegend && !entries.isEmpty()) {
                double rowHeight = legendSize * pt() * 1.5, swatch = legendSize * pt() * 0.8, gap = 0.5 * legendSize * pt();
                List<Double> widths = new ArrayList<>();
                for (LegendEntry entry : entries) widths.add(swatch + gap + width(entry.name, legendSize) + gap);
                if (legendPosition.equals("b") || legendPosition.equals("t")) {
                    double total = 0;
                    for (double w : widths) total += w;
                    legendRect = new Box(region.x + Math.max(0, (region.w - total) / 2),
                        legendPosition.equals("b") ? region.maxY() - rowHeight : region.y, Math.min(total, region.w), rowHeight);
                    double used = rowHeight + 0.3 * baseSize * pt();
                    region = new Box(region.x, legendPosition.equals("b") ? region.y : region.y + used, region.w, region.h - used);
                } else {
                    double columnWidth = 0;
                    for (double w : widths) columnWidth = Math.max(columnWidth, w);
                    double total = rowHeight * entries.size();
                    boolean left = legendPosition.equals("l");
                    legendRect = new Box(left ? region.x : region.maxX() - columnWidth, region.y + Math.max(0, (region.h - total) / 2),
                        columnWidth, Math.min(total, region.h));
                    double used = columnWidth + 0.5 * baseSize * pt();
                    region = new Box(left ? region.x + used : region.x, region.y, region.w - used, region.h);
                }
            }
            if (manualPlot != null && !manualIsInner) region = manualPlot;

            boolean pieOnly = true;
            for (Group g : groups) if (!g.kind.equals("pie") && !g.kind.equals("doughnut")) pieOnly = false;
            if (pieOnly) {
                Box plot = manualPlot != null ? manualPlot : region;
                if (plotFill != null) builder.rect(plot.x, plot.y, plot.w, plot.h, plotFill);
                paintPies(plot);
            } else {
                paintCartesian(region);
            }
            if (legendRect != null) paintLegend(entries, legendRect);
        }

        List<LegendEntry> legendEntries() {
            List<LegendEntry> result = new ArrayList<>();
            for (Group group : groups) {
                if ((group.kind.equals("pie") || group.kind.equals("doughnut")) && !group.series.isEmpty()) {
                    Series series = group.series.get(0);
                    int count = Math.max(series.values.size(), series.categories.size());
                    for (int index = 0; index < count; index++) {
                        Integer own = series.pointFills.get(index);
                        result.add(new LegendEntry(index < series.categories.size() ? series.categories.get(index) : String.valueOf(index + 1),
                            own != null ? own : PptxGraphics.accent(doc, index), false, null));
                    }
                } else if (!group.kind.equals("pie") && !group.kind.equals("doughnut")) {
                    for (Series series : group.series) {
                        boolean isLine = group.kind.equals("line") || group.kind.equals("scatter");
                        result.add(new LegendEntry(series.name.isEmpty() ? "Ряд " + (series.index + 1) : series.name,
                            seriesColor(series, isLine), isLine, markerSymbol(series, group)));
                    }
                }
            }
            return result;
        }

        void paintLegend(List<LegendEntry> entries, Box rect) {
            double rowHeight = legendSize * pt() * 1.5, swatch = legendSize * pt() * 0.8, gap = 0.5 * legendSize * pt();
            double x = rect.x, y = rect.y;
            boolean horizontal = legendPosition.equals("b") || legendPosition.equals("t");
            for (LegendEntry entry : entries) {
                double textWidth = width(entry.name, legendSize), centerY = y + rowHeight / 2;
                if (entry.line) {
                    builder.line(x, centerY, x + swatch, centerY, entry.color, 2.25 * 12700);
                    if (entry.marker != null && !entry.marker.equals("none")) drawMarker(entry.marker, x + swatch / 2, centerY, 5 * pt(), entry.color, null);
                } else {
                    builder.rect(x, centerY - swatch / 2, swatch, swatch, entry.color);
                }
                text(entry.name, new Box(x + swatch + gap, y, textWidth * 1.1 + gap, rowHeight), legendSize, legendColor, false, "left", "center", 0);
                if (horizontal) x += swatch + gap + textWidth + gap; else y += rowHeight;
            }
        }

        // MARK: Кольори й маркери

        int seriesColor(Series series, boolean line) {
            if (line) return series.line != null ? series.line : series.fill != null ? series.fill : PptxGraphics.accent(doc, series.index);
            return series.fill != null ? series.fill : series.line != null ? series.line : PptxGraphics.accent(doc, series.index);
        }

        String markerSymbol(Series series, Group group) {
            if (!group.kind.equals("line") && !group.kind.equals("scatter")) return null;
            String[] cycle = {"diamond", "square", "triangle", "circle"};
            if (series.marker != null) return series.marker.equals("auto") ? cycle[series.index % 4] : series.marker;
            if (group.kind.equals("scatter")) return cycle[series.index % 4];
            return group.markers ? cycle[series.index % 4] : "none";
        }

        void drawMarker(String symbol, double px, double py, double extent, int color, Integer edge) {
            double half = extent / 2;
            List<double[]> points = new ArrayList<>();
            switch (symbol) {
                case "square":
                    builder.rect(px - half, py - half, extent, extent, color, edge, 9525, Pptx.RECT);
                    break;
                case "diamond":
                    points.add(new double[] {px, py - half});
                    points.add(new double[] {px + half, py});
                    points.add(new double[] {px, py + half});
                    points.add(new double[] {px - half, py});
                    builder.polygon(points, true, color, edge, 9525);
                    break;
                case "triangle":
                    points.add(new double[] {px, py - half});
                    points.add(new double[] {px + half, py + half});
                    points.add(new double[] {px - half, py + half});
                    builder.polygon(points, true, color, edge, 9525);
                    break;
                case "none":
                    break;
                default:
                    builder.rect(px - half, py - half, extent, extent, color, edge, 9525, Pptx.ELLIPSE);
                    break;
            }
        }

        // MARK: Шкала

        static double niceStep(double raw) {
            if (!(raw > 0) || Double.isInfinite(raw)) return 1;
            double power = Math.pow(10, Math.floor(Math.log10(raw)));
            double fraction = raw / power;
            double factor = fraction <= 1 ? 1 : fraction <= 2 ? 2 : fraction <= 5 ? 5 : 10;
            return factor * power;
        }

        Scale makeScale(double low, double high, Axis axis, int maxTicks, boolean zeroBased, boolean percent) {
            if (percent) {
                double step = axis != null && axis.major != null ? axis.major : maxTicks >= 9 ? 0.1 : 0.2;
                List<Double> ticks = new ArrayList<>();
                for (int i = 0; i * step <= 1.0 + 1e-9; i++) ticks.add(i * step);
                return new Scale(0, 1, step, ticks);
            }
            double lo = low, hi = high;
            boolean includeZero = zeroBased;
            if (!includeZero && lo > 0 && lo <= hi * 5 / 6) includeZero = true;
            if (includeZero) { lo = Math.min(lo, 0); hi = Math.max(hi, 0); }
            if (hi <= lo) hi = lo + 1;
            double span = hi - lo;
            double step = axis != null && axis.major != null ? axis.major : niceStep(span / Math.max(1, maxTicks));
            double maximum;
            if (axis != null && axis.max != null) maximum = axis.max;
            else if (hi <= 0) maximum = 0;
            else maximum = Math.ceil((hi + 0.05 * span) / step - 1e-9) * step;
            double minimum;
            if (axis != null && axis.min != null) minimum = axis.min;
            else if (lo >= 0 && includeZero) minimum = 0;
            else minimum = Math.floor((lo - 0.05 * span) / step + 1e-9) * step;
            if (maximum <= minimum) maximum = minimum + step;
            List<Double> ticks = new ArrayList<>();
            double value = minimum;
            int guard = 0;
            while (value <= maximum + step * 1e-6 && guard < 200) {
                ticks.add(Math.rint(value * 1e9) / 1e9);
                value += step;
                guard++;
            }
            return new Scale(minimum, maximum, step, ticks);
        }

        // MARK: Осі й область побудови

        /// Мін/макс за даними груп (зі складанням у стопку); null — даних немає.
        static double[] dataRange(List<Group> groups) {
            double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
            for (Group group : groups) {
                if (group.kind.equals("scatter")) {
                    for (Series series : group.series) for (Double v : series.values) if (v != null) { low = Math.min(low, v); high = Math.max(high, v); }
                } else {
                    int count = 0;
                    for (Series series : group.series) count = Math.max(count, series.values.size());
                    if (group.stacked()) {
                        for (int index = 0; index < count; index++) {
                            double positive = 0, negative = 0;
                            for (Series series : group.series) {
                                Double v = index < series.values.size() ? series.values.get(index) : null;
                                if (v != null) { if (v >= 0) positive += v; else negative += v; }
                            }
                            low = Math.min(low, negative);
                            high = Math.max(high, positive);
                        }
                    } else {
                        for (Series series : group.series) for (Double v : series.values) if (v != null) { low = Math.min(low, v); high = Math.max(high, v); }
                    }
                }
            }
            return low <= high ? new double[] {low, high} : null;
        }

        private List<Group> groupsFor(List<Group> primary, int id) {
            List<Group> result = new ArrayList<>();
            for (Group g : primary) if (g.axes.contains(id)) result.add(g);
            return result;
        }

        private String formatFor(Axis axis, List<Group> group, boolean percent) {
            if (percent) return "0%";
            if (axis != null && !axis.sourceLinked && axis.format != null) return axis.format;
            return !group.isEmpty() && !group.get(0).series.isEmpty() ? group.get(0).series.get(0).format : "General";
        }

        // Розкладка області побудови — потрібна вкладеним функціям місця.
        private Box inner;
        private boolean horizontal, reversedCategories, between;
        private int slotCount;

        /// Місце категорії вздовж її осі: {початок, довжина слота}.
        double[] slot(int index) {
            int order = reversedCategories ? slotCount - 1 - index : index;
            if (horizontal) {
                double length = inner.h / slotCount;
                return new double[] {inner.maxY() - (order + 1) * length, length};
            }
            double length = inner.w / slotCount;
            return new double[] {inner.x + order * length, length};
        }

        double categoryCenter(int index) {
            if (between || slotCount < 2) {
                double[] s = slot(index);
                return s[0] + s[1] / 2;
            }
            int order = reversedCategories ? slotCount - 1 - index : index;
            double step = (horizontal ? inner.h : inner.w) / (slotCount - 1);
            return horizontal ? inner.maxY() - order * step : inner.x + order * step;
        }

        double valuePosition(Scale scale, double value, boolean reversed) {
            double fraction = scale.fraction(value);
            if (reversed) fraction = 1 - fraction;
            return horizontal ? inner.x + fraction * inner.w : inner.maxY() - fraction * inner.h;
        }

        void paintCartesian(Box region) {
            List<Group> primary = new ArrayList<>();
            for (Group g : groups) if (!g.kind.equals("pie") && !g.kind.equals("doughnut")) primary.add(g);
            if (primary.isEmpty()) return;
            Group first = primary.get(0);
            horizontal = first.horizontal && first.kind.equals("bar");
            boolean isScatter = first.kind.equals("scatter");

            // Осі: перша пара — основні, друга вісь значень (якщо є) — допоміжна.
            List<Integer> valueAxisIDs = new ArrayList<>();
            Integer categoryAxisID = null;
            for (Group group : primary) {
                for (int id : group.axes) {
                    Axis axis = axes.get(id);
                    if (axis == null) continue;
                    if (!axis.isCategory && !isScatter) { if (!valueAxisIDs.contains(id)) valueAxisIDs.add(id); }
                    else if (axis.isCategory && categoryAxisID == null) categoryAxisID = id;
                    else if (isScatter && !valueAxisIDs.contains(id)) valueAxisIDs.add(id);
                }
            }

            boolean percent = first.grouping.equals("percentStacked");
            // У точковій діаграмі горизонтальна вісь — теж вісь значень (перша); її підписи — числа шкали X.
            Axis categoryAxis = isScatter ? (valueAxisIDs.isEmpty() ? null : axes.get(valueAxisIDs.get(0))) : categoryAxisID == null ? null : axes.get(categoryAxisID);
            int categoryCount = 0;
            if (!isScatter) for (Group g : primary) for (Series s : g.series) categoryCount = Math.max(categoryCount, Math.max(s.categories.size(), s.values.size()));
            List<String> categories = null;
            for (Group g : primary) for (Series s : g.series) if (categories == null && !s.categories.isEmpty()) categories = s.categories;
            if (categories == null) {
                categories = new ArrayList<>();
                for (int i = 0; i < categoryCount; i++) categories.add(String.valueOf(i + 1));
            }

            // Попередня шкала (для ширини підписів): за приблизним розміром області.
            double nominalExtent = horizontal ? region.w * 0.7 : region.h * 0.7;
            Map<Integer, Scale> scales = new HashMap<>();
            Scale scatterX = null;
            for (int order = 0; order < valueAxisIDs.size(); order++) {
                int id = valueAxisIDs.get(order);
                Axis axis = axes.get(id);
                double labelSize = axis != null && axis.labelSize != null ? axis.labelSize : baseSize;
                int ticks = Math.max(3, Math.min(10, (int) (nominalExtent / (labelSize * pt() * 2.2))));
                List<Group> dataGroups = isScatter ? primary : groupsFor(primary, id);
                if (isScatter && order == 0) {
                    // Точкова діаграма: перша вісь значень — X (за xVal), друга — Y.
                    double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY;
                    for (Group g : primary) for (Series s : g.series) for (Double v : s.xValues) if (v != null) { low = Math.min(low, v); high = Math.max(high, v); }
                    if (low <= high) scatterX = makeScale(low, high, axis, ticks, false, false);
                    continue;
                }
                double[] range = dataRange(dataGroups.isEmpty() ? primary : dataGroups);
                if (range == null) continue;
                boolean zeroBased = false;
                for (Group g : primary) if (g.kind.equals("bar") || g.kind.equals("area")) zeroBased = true;
                scales.put(id, makeScale(range[0], range[1], axis, ticks, zeroBased, percent && !isScatter));
            }
            Integer mainID = isScatter ? (valueAxisIDs.size() > 1 ? valueAxisIDs.get(1) : valueAxisIDs.isEmpty() ? null : valueAxisIDs.get(0))
                : valueAxisIDs.isEmpty() ? null : valueAxisIDs.get(0);
            Scale mainScale = mainID == null ? null : scales.get(mainID);
            if (mainScale == null) return;
            Axis mainAxis = axes.get(mainID);
            Integer secondID = isScatter ? null : valueAxisIDs.size() > 1 ? valueAxisIDs.get(1) : null;
            Scale secondScale = secondID == null ? null : scales.get(secondID);

            String mainFormat = formatFor(mainAxis, groupsFor(primary, mainID).isEmpty() ? primary : groupsFor(primary, mainID), percent);

            // Поля під підписи осей.
            double valueLabelSize = mainAxis != null && mainAxis.labelSize != null ? mainAxis.labelSize : baseSize;
            double categoryLabelSize = categoryAxis != null && categoryAxis.labelSize != null ? categoryAxis.labelSize
                : mainAxis != null && mainAxis.labelSize != null ? mainAxis.labelSize : baseSize;
            List<String> valueLabels = new ArrayList<>();
            for (double tick : mainScale.ticks) valueLabels.add(formatNumber(tick, mainFormat));
            boolean showValueLabels = !(mainAxis != null && mainAxis.deleted) && !(mainAxis != null && mainAxis.labelsHidden);
            boolean showCategoryLabels = !isScatter && !(categoryAxis != null && categoryAxis.deleted) && !(categoryAxis != null && categoryAxis.labelsHidden);
            boolean showXLabels = isScatter && scatterX != null && !(categoryAxis != null && categoryAxis.deleted) && !(categoryAxis != null && categoryAxis.labelsHidden);
            String xFormat = categoryAxis != null && !categoryAxis.sourceLinked && categoryAxis.format != null ? categoryAxis.format : "General";
            List<String> xLabels = new ArrayList<>();
            if (scatterX != null) for (double tick : scatterX.ticks) xLabels.add(formatNumber(tick, xFormat));
            double valueLabelWidth = 0;
            if (showValueLabels) {
                double widest = 0;
                for (String label : valueLabels) widest = Math.max(widest, width(label, valueLabelSize));
                valueLabelWidth = widest + 0.5 * valueLabelSize * pt();
            }
            double valueTitleSize = mainAxis != null && mainAxis.titleSize != null ? mainAxis.titleSize : baseSize;
            String valueTitle = mainAxis == null ? null : mainAxis.title;
            double valueTitleSpace = valueTitle == null ? 0 : valueTitleSize * pt() * 1.6;
            String categoryAxisTitle = categoryAxis == null ? null : categoryAxis.title;
            double categoryTitleSize = categoryAxis != null && categoryAxis.titleSize != null ? categoryAxis.titleSize : baseSize;
            double categoryTitleSpace = categoryAxisTitle == null ? 0 : categoryTitleSize * pt() * 1.6;
            double rightSpace = 0.5 * baseSize * pt();
            if (secondScale != null) {
                double widest = 0;
                for (double tick : secondScale.ticks) widest = Math.max(widest, width(formatNumber(tick, null), valueLabelSize));
                rightSpace += widest + 0.5 * valueLabelSize * pt();
            }

            int categoryLines = 1, categorySkip = 1;
            if (manualPlot != null && manualIsInner) {
                inner = manualPlot;
            } else {
                // Підписи категорій: по рядках у слоті, або через один, якщо не влізають.
                double maxLabel = 0;
                for (String label : categories) maxLabel = Math.max(maxLabel, width(label, categoryLabelSize));
                double categoryLabelSpace = 0;
                if (showXLabels) categoryLabelSpace = categoryLabelSize * pt() * 1.25 + 0.5 * categoryLabelSize * pt();
                if (showCategoryLabels) {
                    if (horizontal) {
                        categoryLabelSpace = Math.min(maxLabel * 1.05, region.w * 0.35) + 0.5 * categoryLabelSize * pt();
                    } else {
                        double slot = (region.w - valueLabelWidth - valueTitleSpace - rightSpace) / Math.max(1, categoryCount);
                        categoryLines = Math.max(1, (int) Math.ceil(maxLabel * 1.05 / Math.max(slot, 1)));
                        if (categoryLines > 2) { categorySkip = Math.max(1, (int) Math.ceil(maxLabel * 1.15 / Math.max(slot, 1))); categoryLines = 1; }
                        categoryLabelSpace = categoryLines * categoryLabelSize * pt() * 1.25 + 0.5 * categoryLabelSize * pt();
                    }
                }
                if (horizontal) {
                    // Горизонтальні смуги: підписи категорій ліворуч, значень унизу.
                    double bottomSpace = (showValueLabels ? valueLabelSize * pt() * 1.25 + 0.5 * valueLabelSize * pt() : 0) + valueTitleSpace;
                    inner = new Box(region.x + categoryLabelSpace + categoryTitleSpace, region.y + 0.3 * baseSize * pt(),
                        region.w - categoryLabelSpace - categoryTitleSpace - rightSpace, region.h - bottomSpace - 0.3 * baseSize * pt());
                } else {
                    inner = new Box(region.x + valueLabelWidth + valueTitleSpace, region.y + 0.3 * baseSize * pt(),
                        region.w - valueLabelWidth - valueTitleSpace - rightSpace, region.h - categoryLabelSpace - categoryTitleSpace - 0.3 * baseSize * pt());
                }
            }
            if (!(inner.w > 10 && inner.h > 10)) return;
            if (plotFill != null) builder.rect(inner.x, inner.y, inner.w, inner.h, plotFill);

            reversedCategories = categoryAxis != null && categoryAxis.reversed;
            boolean reversedValues = mainAxis != null && mainAxis.reversed;
            Axis firstValue = valueAxisIDs.isEmpty() ? null : axes.get(valueAxisIDs.get(0));
            between = (firstValue == null ? "between" : firstValue.crossBetween).equals("between") || first.kind.equals("bar");
            slotCount = Math.max(1, categoryCount);

            // Сітка й осі значень.
            int gridColor = mainAxis != null && mainAxis.gridColor != null ? mainAxis.gridColor : 0xFFD9D9D9;
            if (mainAxis != null && mainAxis.gridlines) {
                for (double tick : mainScale.ticks) {
                    double position = valuePosition(mainScale, tick, reversedValues);
                    if (horizontal) builder.line(position, inner.y, position, inner.maxY(), gridColor, mainAxis.gridWidth);
                    else builder.line(inner.x, position, inner.maxX(), position, gridColor, mainAxis.gridWidth);
                }
            }
            Axis secondAxis = secondID == null ? null : axes.get(secondID);
            if (secondAxis != null && secondAxis.gridlines && scales.get(secondID) != null && !(mainAxis != null && mainAxis.gridlines)) {
                Scale scale = scales.get(secondID);
                for (double tick : scale.ticks) {
                    double y = inner.maxY() - scale.fraction(tick) * inner.h;
                    builder.line(inner.x, y, inner.maxX(), y, gridColor, secondAxis.gridWidth);
                }
            }

            // Точкова: сітка по X.
            if (isScatter && scatterX != null && categoryAxis != null && categoryAxis.gridlines) {
                for (double tick : scatterX.ticks) {
                    double x = inner.x + scatterX.fraction(tick) * inner.w;
                    builder.line(x, inner.y, x, inner.maxY(), categoryAxis.gridColor != null ? categoryAxis.gridColor : gridColor, categoryAxis.gridWidth);
                }
            }

            // Ряди.
            for (Group group : primary) {
                switch (group.kind) {
                    case "bar":
                        paintBars(group, categories, categoryCount, scaleFor(group, scales, mainScale), reversedValues, group.grouping.equals("percentStacked"));
                        break;
                    case "line": case "area":
                        paintLines(group, categoryCount, scaleFor(group, scales, mainScale), group.kind.equals("area"), group.grouping.equals("percentStacked"), reversedValues);
                        break;
                    case "scatter":
                        if (scatterX != null) paintScatter(group, scatterX, mainScale);
                        break;
                    default:
                        break;
                }
            }

            // Лінії осей. Вісь категорій — на нулі шкали (у межах шкали).
            if (isScatter && categoryAxis != null && !categoryAxis.deleted && (categoryAxis.lineVisible || !categoryAxis.hasShapeProperties)) {
                double zero = Math.min(Math.max(0, mainScale.min), mainScale.max);
                double y = valuePosition(mainScale, zero, reversedValues);
                builder.line(inner.x, y, inner.maxX(), y, categoryAxis.lineColor != null ? categoryAxis.lineColor : gray(0.5), categoryAxis.lineWidth);
            } else if (categoryAxis != null && categoryAxis.lineVisible && !categoryAxis.deleted) {
                double zero = Math.min(Math.max(0, mainScale.min), mainScale.max);
                int color = categoryAxis.lineColor != null ? categoryAxis.lineColor : gray(0.5);
                if (horizontal) {
                    double x = valuePosition(mainScale, zero, reversedValues);
                    builder.line(x, inner.y, x, inner.maxY(), color, categoryAxis.lineWidth);
                } else {
                    double y = valuePosition(mainScale, zero, reversedValues);
                    builder.line(inner.x, y, inner.maxX(), y, color, categoryAxis.lineWidth);
                }
            }
            if (mainAxis != null && mainAxis.lineVisible && !mainAxis.deleted && mainAxis.lineColor != null) {
                if (horizontal) builder.line(inner.x, inner.maxY(), inner.maxX(), inner.maxY(), mainAxis.lineColor, mainAxis.lineWidth);
                else builder.line(inner.x, inner.y, inner.x, inner.maxY(), mainAxis.lineColor, mainAxis.lineWidth);
            }

            // Підписи осей.
            int labelColorValue = mainAxis != null && mainAxis.labelColor != null ? mainAxis.labelColor : baseColor;
            int labelColorCategory = categoryAxis != null && categoryAxis.labelColor != null ? categoryAxis.labelColor : baseColor;
            if (showValueLabels) {
                for (int i = 0; i < mainScale.ticks.size() && i < valueLabels.size(); i++) {
                    double tick = mainScale.ticks.get(i);
                    String label = valueLabels.get(i);
                    double position = valuePosition(mainScale, tick, reversedValues);
                    if (horizontal) {
                        double boxWidth = width(label, valueLabelSize) * 1.2 + 4 * pt();
                        text(label, new Box(position - boxWidth / 2, inner.maxY() + 0.25 * valueLabelSize * pt(), boxWidth, valueLabelSize * pt() * 1.3), valueLabelSize, labelColorValue);
                    } else {
                        double boxHeight = valueLabelSize * pt() * 1.3;
                        text(label, new Box(inner.x - valueLabelWidth, position - boxHeight / 2, valueLabelWidth - 0.35 * valueLabelSize * pt(), boxHeight),
                            valueLabelSize, labelColorValue, false, "right", "center", 0);
                    }
                }
            }
            if (secondScale != null && secondAxis != null && !secondAxis.deleted && !secondAxis.labelsHidden) {
                String secondFormat = formatFor(secondAxis, groupsFor(primary, secondID), false);
                double size = secondAxis.labelSize != null ? secondAxis.labelSize : baseSize;
                for (double tick : secondScale.ticks) {
                    String label = formatNumber(tick, secondFormat);
                    double y = inner.maxY() - secondScale.fraction(tick) * inner.h;
                    double boxHeight = size * pt() * 1.3;
                    text(label, new Box(inner.maxX() + 0.35 * valueLabelSize * pt(), y - boxHeight / 2, rightSpace, boxHeight), size,
                        secondAxis.labelColor != null ? secondAxis.labelColor : baseColor, false, "left", "center", 0);
                }
            }
            if (showCategoryLabels) {
                for (int index = 0; index < categoryCount; index += categorySkip) {
                    String label = index < categories.size() ? categories.get(index) : "";
                    double[] place = slot(index);
                    if (horizontal) {
                        text(label, new Box(region.x + categoryTitleSpace, place[0], inner.x - region.x - categoryTitleSpace - 0.35 * categoryLabelSize * pt(), place[1]),
                            categoryLabelSize, labelColorCategory, false, "right", "center", 0);
                    } else {
                        double center = categoryCenter(index);
                        double boxWidth = place[1] * categorySkip;
                        text(label, new Box(center - boxWidth / 2, inner.maxY() + 0.3 * categoryLabelSize * pt(), boxWidth, categoryLines * categoryLabelSize * pt() * 1.25),
                            categoryLabelSize, labelColorCategory, false, "center", "top", 0);
                    }
                }
            }
            if (showXLabels) {
                for (int i = 0; i < scatterX.ticks.size() && i < xLabels.size(); i++) {
                    double x = inner.x + scatterX.fraction(scatterX.ticks.get(i)) * inner.w;
                    double boxWidth = width(xLabels.get(i), categoryLabelSize) * 1.2 + 4 * pt();
                    text(xLabels.get(i), new Box(x - boxWidth / 2, inner.maxY() + 0.3 * categoryLabelSize * pt(), boxWidth, categoryLabelSize * pt() * 1.3),
                        categoryLabelSize, labelColorCategory);
                }
            }
            if (valueTitle != null) {
                double length = Math.min(inner.h, width(valueTitle, valueTitleSize) * 1.2 + 10 * pt());
                if (horizontal) {
                    text(valueTitle, new Box(inner.x, region.maxY() - valueTitleSize * pt() * 1.4, inner.w, valueTitleSize * pt() * 1.4), valueTitleSize, baseColor);
                } else {
                    double cx = region.x + valueTitleSpace / 2, cy = inner.midY();
                    text(valueTitle, new Box(cx - length / 2, cy - valueTitleSize * pt() * 0.7, length, valueTitleSize * pt() * 1.4),
                        valueTitleSize, baseColor, false, "center", "center", -90);
                }
            }
            if (categoryAxisTitle != null) {
                if (horizontal) {
                    double length = Math.min(inner.h, width(categoryAxisTitle, categoryTitleSize) * 1.2 + 10 * pt());
                    double cx = region.x + categoryTitleSpace / 2, cy = inner.midY();
                    text(categoryAxisTitle, new Box(cx - length / 2, cy - categoryTitleSize * pt() * 0.7, length, categoryTitleSize * pt() * 1.4),
                        categoryTitleSize, baseColor, false, "center", "center", -90);
                } else {
                    text(categoryAxisTitle, new Box(inner.x, region.maxY() - categoryTitleSize * pt() * 1.4, inner.w, categoryTitleSize * pt() * 1.4), categoryTitleSize, baseColor);
                }
            }
        }

        private Scale scaleFor(Group group, Map<Integer, Scale> scales, Scale mainScale) {
            for (int id : group.axes) {
                Scale found = scales.get(id);
                Axis axis = axes.get(id);
                if (found != null && axis != null && !axis.isCategory) return found;
            }
            return mainScale;
        }

        // MARK: Стовпці

        void paintBars(Group group, List<String> categories, int count, Scale scale, boolean reversedValues, boolean percent) {
            boolean stacked = group.stacked();
            int clusters = stacked ? 1 : Math.max(1, group.series.size());
            double gap = group.gap / 100;
            double overlap = stacked ? 1.0 : Math.max(-1, Math.min(1, group.overlap / 100));
            double span = clusters - (clusters - 1) * overlap;
            double zero = Math.min(Math.max(0, scale.min), scale.max);
            for (int index = 0; index < count; index++) {
                double[] place = slot(index);
                double barLength = place[1] / (span + gap);
                double groupStart = place[0] + (place[1] - barLength * span) / 2;
                double positive = 0, negative = 0, total = 0;
                for (Series series : group.series) {
                    if (index < series.values.size()) total += Math.abs(series.values.get(index) == null ? 0 : series.values.get(index));
                }
                for (int order = 0; order < group.series.size(); order++) {
                    Series series = group.series.get(order);
                    if (index >= series.values.size() || series.values.get(index) == null) continue;
                    double raw = series.values.get(index);
                    double value = raw;
                    if (percent) value = total > 0 ? raw / total : 0;
                    double from = zero, to = value;
                    if (stacked) {
                        if (value >= 0) { from = positive; positive += value; to = positive; } else { from = negative; negative += value; to = negative; }
                    }
                    double start = groupStart + (stacked ? 0 : order * barLength * (1 - overlap));
                    double p0 = valuePosition(scale, from, reversedValues), p1 = valuePosition(scale, to, reversedValues);
                    Box box = horizontal ? new Box(Math.min(p0, p1), start, Math.abs(p1 - p0), barLength) : new Box(start, Math.min(p0, p1), barLength, Math.abs(p1 - p0));
                    Integer color = null;
                    if (!series.noFill) {
                        Integer own = series.pointFills.get(index);
                        color = own != null ? own : group.varyColors && group.series.size() == 1 ? Integer.valueOf(PptxGraphics.accent(doc, index)) : Integer.valueOf(seriesColor(series, false));
                    }
                    Integer edge = series.noLine ? null : series.line;
                    if (box.w > 0 || box.h > 0) {
                        builder.rect(box.x, box.y, box.w, box.h, color, edge, series.lineWidth != null ? series.lineWidth : 9525, Pptx.RECT);
                    }
                    // Підпис значення.
                    Labels labels = series.labels != null ? series.labels : group.labels;
                    if (labels != null && labels.any()) {
                        double shown = percent ? value : raw;
                        List<String> parts = new ArrayList<>();
                        if (labels.category && index < categories.size()) parts.add(categories.get(index));
                        if (labels.series) parts.add(series.name);
                        if (labels.value || labels.percent) {
                            String code = labels.format != null ? labels.format : percent ? "0%" : series.format;
                            parts.add(formatNumber(shown, code));
                        }
                        String label = join(labels.separator, parts);
                        double labelSize = labels.size != null ? labels.size : baseSize;
                        double boxWidth = width(label, labelSize) * 1.2 + 4 * pt(), boxHeight = labelSize * pt() * 1.3;
                        String positionName = labels.position != null ? labels.position : stacked ? "ctr" : "outEnd";
                        boolean isNegative = value < 0;
                        double cx = box.midX(), cy = box.midY();
                        boolean inside = false;
                        switch (positionName) {
                            case "outEnd":
                                if (horizontal) cx = isNegative ? box.x - boxWidth / 2 - 2 * pt() : box.maxX() + boxWidth / 2 + 2 * pt();
                                else cy = isNegative ? box.maxY() + boxHeight / 2 + 2 * pt() : box.y - boxHeight / 2 - 2 * pt();
                                break;
                            case "inEnd":
                                inside = true;
                                if (horizontal) cx = isNegative ? box.x + boxWidth / 2 + 2 * pt() : box.maxX() - boxWidth / 2 - 2 * pt();
                                else cy = isNegative ? box.maxY() - boxHeight / 2 - 2 * pt() : box.y + boxHeight / 2 + 2 * pt();
                                break;
                            case "inBase":
                                inside = true;
                                if (horizontal) cx = isNegative ? box.maxX() - boxWidth / 2 - 2 * pt() : box.x + boxWidth / 2 + 2 * pt();
                                else cy = isNegative ? box.y + boxHeight / 2 + 2 * pt() : box.maxY() - boxHeight / 2 - 2 * pt();
                                break;
                            default:
                                inside = true;
                                break;
                        }
                        int textColor = labels.color != null ? labels.color : baseColor;
                        if (labels.color == null && inside && color != null) textColor = contrast(color);
                        text(label, new Box(cx - boxWidth / 2, cy - boxHeight / 2, boxWidth, boxHeight), labelSize, textColor, labels.bold, "center", "center", 0);
                    }
                }
            }
        }

        /// Білий або чорний — що читається на цьому тлі.
        static int contrast(int color) {
            double luma = 0.299 * ((color >> 16) & 0xFF) / 255 + 0.587 * ((color >> 8) & 0xFF) / 255 + 0.114 * (color & 0xFF) / 255;
            return luma < 0.55 ? 0xFFFFFFFF : gray(0.1);
        }

        // MARK: Лінії й області

        /// Згладжена крива Катмулла — Рома через точки (8 кроків на відрізок).
        static List<double[]> smoothed(List<double[]> points) {
            if (points.size() <= 2) return points;
            List<double[]> result = new ArrayList<>();
            for (int index = 0; index < points.size() - 1; index++) {
                double[] p0 = points.get(Math.max(0, index - 1)), p1 = points.get(index), p2 = points.get(index + 1), p3 = points.get(Math.min(points.size() - 1, index + 2));
                for (int step = 0; step < 8; step++) {
                    double t = step / 8.0, t2 = t * t, t3 = t2 * t;
                    result.add(new double[] {blend(p0[0], p1[0], p2[0], p3[0], t, t2, t3), blend(p0[1], p1[1], p2[1], p3[1], t, t2, t3)});
                }
            }
            result.add(points.get(points.size() - 1));
            return result;
        }

        private static double blend(double a, double b, double c, double d, double t, double t2, double t3) {
            return 0.5 * ((2 * b) + (-a + c) * t + (2 * a - 5 * b + 4 * c - d) * t2 + (-a + 3 * b - 3 * c + d) * t3);
        }

        private double y(Scale scale, double value, boolean reversedValues) {
            double fraction = scale.fraction(value);
            if (reversedValues) fraction = 1 - fraction;
            return inner.maxY() - fraction * inner.h;
        }

        void paintLines(Group group, int count, Scale scale, boolean area, boolean percent, boolean reversedValues) {
            double baseline = Math.min(Math.max(0, scale.min), scale.max);
            double[] lower = new double[count], cumulative = new double[count];
            for (int i = 0; i < count; i++) lower[i] = baseline;
            List<Object[]> markersToDraw = new ArrayList<>();   // {символ, x, y, розмір, колір}
            List<Object[]> labelsToDraw = new ArrayList<>();    // {текст, x, y, Labels}
            for (Series series : group.series) {
                List<List<double[]>> runs = new ArrayList<>(), floors = new ArrayList<>();
                runs.add(new ArrayList<>());
                floors.add(new ArrayList<>());
                for (int index = 0; index < count; index++) {
                    Double v = index < series.values.size() ? series.values.get(index) : null;
                    if (v == null) {
                        runs.add(new ArrayList<>());
                        floors.add(new ArrayList<>());
                        continue;
                    }
                    double value = v;
                    if (percent) {
                        double total = 0;
                        for (Series other : group.series) if (index < other.values.size()) total += Math.abs(other.values.get(index) == null ? 0 : other.values.get(index));
                        value = total > 0 ? value / total : 0;
                    }
                    double base = group.stacked() ? cumulative[index] : 0;
                    if (group.stacked()) cumulative[index] += value;
                    double top = base + value;
                    double px = categoryCenter(index), py = y(scale, top, reversedValues);
                    runs.get(runs.size() - 1).add(new double[] {px, py});
                    floors.get(floors.size() - 1).add(new double[] {px, y(scale, group.stacked() ? lower[index] : baseline, reversedValues)});
                    int color = seriesColor(series, true);
                    String symbol = markerSymbol(series, group);
                    if (!area && symbol != null && !symbol.equals("none")) {
                        markersToDraw.add(new Object[] {symbol, px, py, series.markerSize * pt(), series.markerFill != null ? series.markerFill : color});
                    }
                    Labels labels = series.labels != null ? series.labels : group.labels;
                    if (labels != null && labels.any()) {
                        List<String> parts = new ArrayList<>();
                        if (labels.series) parts.add(series.name);
                        if (labels.value) parts.add(formatNumber(value, labels.format != null ? labels.format : percent ? "0%" : series.format));
                        labelsToDraw.add(new Object[] {join(labels.separator, parts), px, py, labels});
                    }
                }
                int color = seriesColor(series, true);
                double widthEMU = series.lineWidth != null ? series.lineWidth : area ? 9525 : 28575;
                for (int r = 0; r < runs.size(); r++) {
                    List<double[]> run = runs.get(r);
                    if (run.isEmpty()) continue;
                    List<double[]> path = series.smooth && !area ? smoothed(run) : run;
                    if (area) {
                        List<double[]> shape = new ArrayList<>(path);
                        List<double[]> floor = floors.get(r);
                        for (int i = floor.size() - 1; i >= 0; i--) shape.add(floor.get(i));
                        builder.polygon(shape, true, series.noFill ? null : series.fill != null ? series.fill : Integer.valueOf(PptxGraphics.accent(doc, series.index)),
                            series.noLine || series.line == null ? null : series.line, widthEMU);
                    } else if (!series.noLine && run.size() >= 2) {
                        builder.polygon(path, false, null, color, widthEMU);
                    }
                }
                if (group.stacked()) System.arraycopy(cumulative, 0, lower, 0, count);
            }
            for (Object[] m : markersToDraw) drawMarker((String) m[0], (Double) m[1], (Double) m[2], (Double) m[3], (Integer) m[4], (Integer) m[4]);
            for (Object[] l : labelsToDraw) {
                String label = (String) l[0];
                if (label.isEmpty()) continue;
                Labels labels = (Labels) l[3];
                double labelSize = labels.size != null ? labels.size : baseSize;
                double boxWidth = width(label, labelSize) * 1.2 + 4 * pt(), boxHeight = labelSize * pt() * 1.3;
                double cx = (Double) l[1], cy = (Double) l[2];
                switch (labels.position != null ? labels.position : "r") {
                    case "t": cy -= boxHeight / 2 + 4 * pt(); break;
                    case "b": cy += boxHeight / 2 + 4 * pt(); break;
                    case "l": cx -= boxWidth / 2 + 4 * pt(); break;
                    case "ctr": break;
                    default: cx += boxWidth / 2 + 4 * pt(); break;
                }
                text(label, new Box(cx - boxWidth / 2, cy - boxHeight / 2, boxWidth, boxHeight), labelSize, labels.color != null ? labels.color : baseColor, labels.bold, "center", "center", 0);
            }
        }

        // MARK: Точки

        void paintScatter(Group group, Scale x, Scale y) {
            for (Series series : group.series) {
                List<double[]> points = new ArrayList<>();
                for (int index = 0; index < series.values.size(); index++) {
                    if (index >= series.xValues.size()) continue;
                    Double xv = series.xValues.get(index), yv = series.values.get(index);
                    if (xv == null || yv == null) continue;
                    points.add(new double[] {inner.x + x.fraction(xv) * inner.w, inner.maxY() - y.fraction(yv) * inner.h});
                }
                int color = seriesColor(series, true);
                if (!series.noLine && points.size() >= 2) {
                    builder.polygon(series.smooth ? smoothed(points) : points, false, null, color, series.lineWidth != null ? series.lineWidth : 28575);
                }
                String symbol = markerSymbol(series, group);
                if (symbol != null && !symbol.equals("none")) {
                    int fill = series.markerFill != null ? series.markerFill : color;
                    for (double[] p : points) drawMarker(symbol, p[0], p[1], series.markerSize * pt(), fill, fill);
                }
            }
        }

        // MARK: Кругова й кільцева

        void paintPies(Box plot) {
            if (groups.isEmpty() || groups.get(0).series.isEmpty()) return;
            Group group = groups.get(0);
            Series series = group.series.get(0);
            double[] values = new double[series.values.size()];
            double total = 0;
            for (int i = 0; i < values.length; i++) {
                values[i] = Math.max(0, series.values.get(i) == null ? 0 : series.values.get(i));
                total += values[i];
            }
            if (!(total > 0)) return;
            Labels labels = series.labels != null ? series.labels : group.labels;
            boolean outside = labels != null && "outEnd".equals(labels.position);
            double labelSize = labels != null && labels.size != null ? labels.size : baseSize;
            double margin = labels != null && labels.any() && outside ? labelSize * pt() * 2.5 : 0.05 * Math.min(plot.w, plot.h);
            double diameter = Math.min(plot.w, plot.h) - 2 * margin;
            if (!(diameter > 10)) return;
            double cx = plot.midX(), cy = plot.midY(), radius = diameter / 2;
            double hole = group.kind.equals("doughnut") ? radius * Math.max(0.1, Math.min(0.9, group.hole / 100)) : 0;
            double angle = (group.firstAngle - 90) * Math.PI / 180;   // 0° — 12 годин, за годинниковою стрілкою
            for (int index = 0; index < values.length; index++) {
                double value = values[index];
                if (!(value > 0)) continue;
                double sweep = value / total * 2 * Math.PI;
                Integer own = series.pointFills.get(index);
                int color = own != null ? own : group.varyColors ? PptxGraphics.accent(doc, index) : seriesColor(series, false);
                int steps = Math.max(2, (int) Math.ceil(sweep / (Math.PI / 90)));
                List<double[]> shape = new ArrayList<>();
                if (hole <= 0) shape.add(new double[] {cx, cy});
                for (int step = 0; step <= steps; step++) {
                    double a = angle + sweep * step / steps;
                    shape.add(new double[] {cx + radius * Math.cos(a), cy + radius * Math.sin(a)});
                }
                if (hole > 0) {
                    for (int step = steps; step >= 0; step--) {
                        double a = angle + sweep * step / steps;
                        shape.add(new double[] {cx + hole * Math.cos(a), cy + hole * Math.sin(a)});
                    }
                }
                int edge = series.line != null ? series.line : 0xFFFFFFFF;
                builder.polygon(shape, true, color, series.noLine ? null : Integer.valueOf(edge), series.lineWidth != null ? series.lineWidth : 12700);
                if (labels != null && labels.any()) {
                    List<String> parts = new ArrayList<>();
                    if (labels.category && index < series.categories.size()) parts.add(series.categories.get(index));
                    if (labels.series) parts.add(series.name);
                    if (labels.value) parts.add(formatNumber(series.values.get(index) == null ? 0 : series.values.get(index), labels.format != null ? labels.format : series.format));
                    if (labels.percent) parts.add(formatNumber(value / total, labels.format != null && labels.format.contains("%") ? labels.format : "0%"));
                    String label = join(labels.separator, parts);
                    double middle = angle + sweep / 2;
                    double boxWidth = width(label, labelSize) * 1.2 + 4 * pt(), boxHeight = labelSize * pt() * 1.3;
                    double distance = hole > 0 ? (radius + hole) / 2 : radius * 0.65;
                    boolean inside = true;
                    switch (labels.position != null ? labels.position : "bestFit") {
                        case "outEnd":
                            distance = radius + Math.max(boxWidth, boxHeight) / 2 * 0.9 + 2 * pt();
                            inside = false;
                            break;
                        case "ctr":
                            distance = hole > 0 ? (radius + hole) / 2 : radius * 0.5;
                            break;
                        case "inEnd":
                            distance = hole > 0 ? (radius + hole) / 2 : radius * 0.78;
                            break;
                        default:
                            if (value / total < 0.06) {
                                distance = radius + Math.max(boxWidth, boxHeight) / 2 * 0.9 + 2 * pt();
                                inside = false;
                            }
                            break;
                    }
                    double lx = cx + distance * Math.cos(middle), ly = cy + distance * Math.sin(middle);
                    int textColor = labels.color != null ? labels.color : baseColor;
                    if (labels.color == null && inside) textColor = contrast(color);
                    text(label, new Box(lx - boxWidth / 2, ly - boxHeight / 2, boxWidth, boxHeight), labelSize, textColor, labels.bold, "center", "center", 0);
                }
                angle += sweep;
            }
        }
    }
}
