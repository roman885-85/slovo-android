package ua.church.slovo.android;

import android.graphics.RectF;

import org.w3c.dom.Element;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import static ua.church.slovo.android.Pptx.attr;
import static ua.church.slovo.android.Pptx.attrEnding;
import static ua.church.slovo.android.Pptx.child;
import static ua.church.slovo.android.Pptx.children;
import static ua.church.slovo.android.Pptx.desc;
import static ua.church.slovo.android.Pptx.descs;
import static ua.church.slovo.android.Pptx.local;
import static ua.church.slovo.android.Pptx.number;
import static ua.church.slovo.android.Pptx.resolve;

/// Таблиці (`a:tbl`), діаграми (`c:chart`) і SmartArt (`dgm:*`) у слайді — `p:graphicFrame`.
///
/// Кожну з них розкладаємо на звичайні фігури слайда: прямокутники із заливкою й текстом, лінії, многокутники
/// (частки круга, стрілки, ломані рядів). Далі їх малює той самий `Pptx`, що й решту слайда, — тому працюють і
/// анімація (фігури мають предком номер кадра, ефект на таблицю діє на всі її частини), і morph, і кадри для зали.
/// Рядок за рядком те саме, що «Слово» для Mac (`PPTXGraphicFrames.swift`) і Windows (`PPTXGraphicFrames.cs`):
/// правило власника — три платформи ведуть себе однаково. Діаграми — `PptxCharts`.
///
/// Чого тут немає — і це сказано чесно: висота рядка таблиці береться з файла (PowerPoint сам підганяє її під текст
/// при збереженні, ми — ні), діагональні межі клітинок, 3D-діаграми малюються пласкими, вторинна вісь — лише з власною
/// шкалою, SmartArt без знімка (`dsp:drawing`) малюється простим рядом блоків за текстами моделі даних.
final class PptxGraphics {

    private PptxGraphics() { }

    /// Збирач фігур однієї рамки: місця в EMU від лівого верхнього кута кадра → частки полотна.
    static final class Builder {
        final Pptx doc;
        /// Лівий верхній кут рамки на слайді (EMU, у системі координат групи, якщо кадр у групі) і розмір.
        final double originX, originY, width, height;
        final Pptx.Group transform;
        final List<Integer> ancestry;
        final boolean decoration;
        final List<Pptx.Shape> shapes = new ArrayList<>();

        Builder(Pptx doc, double originX, double originY, double width, double height, Pptx.Group transform, List<Integer> ancestry, boolean decoration) {
            this.doc = doc;
            this.originX = originX;
            this.originY = originY;
            this.width = width;
            this.height = height;
            this.transform = transform;
            this.ancestry = ancestry;
            this.decoration = decoration;
        }

        /// EMU в одному пункті тексту. Android малює напис у справжніх пунктах (висота полотна / 12 700), тож і
        /// розкладка діаграми рахується в них — підписи влазять у місця, залишені для них.
        double pt() { return 12700; }

        RectF fraction(double x, double y, double w, double h) {
            double[] r = {originX + x, originY + y, w, h};
            if (transform != null) r = transform.apply(r[0], r[1], r[2], r[3]);
            return new RectF((float) (r[0] / doc.canvasW), (float) (r[1] / doc.canvasH),
                (float) ((r[0] + r[2]) / doc.canvasW), (float) ((r[1] + r[3]) / doc.canvasH));
        }

        /// Ширина лінії в частках висоти полотна (група її не змінює — як і в решти фігур).
        float lineWidth(double emu) { return (float) (emu / doc.canvasH); }

        Pptx.Shape base(double x, double y, double w, double h) {
            Pptx.Shape s = new Pptx.Shape();
            s.frame = fraction(x, y, w, h);
            s.ancestry = ancestry;
            s.decoration = decoration;
            return s;
        }

        void rect(double x, double y, double w, double h, Integer fill, Integer stroke, double strokeWidth, int outline) {
            if (!(w > 0 && h > 0) || fill == null && (stroke == null || !(strokeWidth > 0))) return;
            Pptx.Shape s = base(x, y, w, h);
            if (fill != null) {
                s.fill.kind = Pptx.FILL_SOLID;
                s.fill.color = fill;
            }
            s.strokeColor = stroke;
            s.strokeWidth = stroke == null ? 0 : lineWidth(strokeWidth);
            s.outline = outline;
            shapes.add(s);
        }

        void rect(double x, double y, double w, double h, Integer fill) { rect(x, y, w, h, fill, null, 0, Pptx.RECT); }

        /// Пряма лінія від (ax, ay) до (bx, by). `extend` — на скільки подовжити кінці вздовж лінії: межі таблиці
        /// сходяться в кутах без щілин.
        void line(double ax, double ay, double bx, double by, int color, double width, double extend) {
            if (extend > 0) {
                if (ay == by) { ax -= extend; bx += extend; } else if (ax == bx) { ay -= extend; by += extend; }
            }
            Pptx.Shape s = base(Math.min(ax, bx), Math.min(ay, by), Math.abs(bx - ax), Math.abs(by - ay));
            s.outline = Pptx.LINE;
            s.strokeColor = color;
            s.strokeWidth = lineWidth(width);
            // Лінія малюється з лівого верхнього кута в правий нижній; «знизу вгору» — це віддзеркалення по вертикалі.
            s.flipV = (bx - ax) * (by - ay) < 0;
            shapes.add(s);
        }

        void line(double ax, double ay, double bx, double by, int color, double width) { line(ax, ay, bx, by, color, width, 0); }

        /// Многокутник (`closed`) або ламана (`!closed`): вершини {x, y} в EMU від кута кадра.
        void polygon(List<double[]> points, boolean closed, Integer fill, Integer stroke, double strokeWidth) {
            if (points.size() < 2) return;
            double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
            for (double[] p : points) {
                minX = Math.min(minX, p[0]); maxX = Math.max(maxX, p[0]);
                minY = Math.min(minY, p[1]); maxY = Math.max(maxY, p[1]);
            }
            double w = Math.max(maxX - minX, 1), h = Math.max(maxY - minY, 1);
            Pptx.Shape s = base(minX, minY, w, h);
            s.outline = Pptx.POLYGON;
            s.points = new float[points.size() * 2];
            for (int i = 0; i < points.size(); i++) {
                s.points[i * 2] = (float) ((points.get(i)[0] - minX) / w);
                s.points[i * 2 + 1] = (float) ((points.get(i)[1] - minY) / h);
            }
            s.closed = closed;
            if (fill != null && closed) {
                s.fill.kind = Pptx.FILL_SOLID;
                s.fill.color = fill;
            }
            s.strokeColor = stroke;
            s.strokeWidth = stroke == null ? 0 : lineWidth(strokeWidth);
            if (s.strokeColor == null && !(closed && fill != null)) return;
            shapes.add(s);
        }

        /// Один рядок тексту без полів — підписи осей, легенди, значення. `alignment`: left, center, right.
        void label(String text, double x, double y, double w, double h, double size, int color, boolean bold,
                   String alignment, String anchor, double rotation, String font) {
            if (text == null || text.isEmpty() || !(w > 0 && h > 0)) return;
            Pptx.Shape s = base(x, y, w, h);
            Pptx.Para para = new Pptx.Para();
            para.align = alignment;
            Pptx.Run run = new Pptx.Run();
            run.text = text;
            run.size = (float) size;
            run.bold = bold;
            run.color = color;
            run.font = font;
            para.runs.add(run);
            s.paragraphs = new ArrayList<>();
            s.paragraphs.add(para);
            s.anchor = anchor;
            s.rotation = (float) rotation;
            s.insets = new float[] {0, 0, 0, 0};
            shapes.add(s);
        }
    }

    // MARK: - Вхід

    static List<Pptx.Shape> graphicFrame(Pptx doc, Element element, Pptx.Part part, Pptx.Group transform, List<Integer> groups, boolean decoration) {
        List<Pptx.Shape> none = new ArrayList<>();
        double[] box = Pptx.frame(element);
        Element data = desc(element, "graphicData");
        if (box == null || !(box[2] > 0) || !(box[3] > 0) || data == null) return none;
        String uri = attr(data, "uri") == null ? "" : attr(data, "uri");
        int frameId = Pptx.shapeId(element);
        List<Integer> ancestry = groups;
        if (frameId != 0) {
            ancestry = new ArrayList<>(groups);
            ancestry.add(frameId);
        }
        Builder b = new Builder(doc, box[0], box[1], box[2], box[3], transform, ancestry, decoration);
        Element table = child(data, "tbl");
        Element chart = child(data, "chart");
        Element ids = child(data, "relIds");
        if (uri.endsWith("/table") && table != null) {
            buildTable(doc, table, b);
        } else if (uri.endsWith("/chart") && chart != null && attrEnding(chart, ":id") != null && part.relations.get(attrEnding(chart, ":id")) != null) {
            // Діаграма розкладається там, де вона стоїть на слайді: група міняє її розмір, але не кегль підписів
            // (як і в PowerPoint), тож підписи рахуємо вже в розмірі на слайді.
            double[] placed = transform == null ? box : transform.apply(box[0], box[1], box[2], box[3]);
            b = new Builder(doc, placed[0], placed[1], placed[2], placed[3], null, ancestry, decoration);
            PptxCharts.build(doc, resolve(part.relations.get(attrEnding(chart, ":id")), part.name), b);
        } else if (uri.endsWith("/diagram") && ids != null) {
            buildDiagram(doc, ids, part, b);
        }
        return b.shapes;
    }

    // MARK: - Кольори

    /// Колір із самого елемента кольору: `srgbClr`, `schemeClr`, `sysClr`, `prstClr`.
    static Integer colourElement(Pptx doc, Element element) {
        switch (local(element)) {
            case "sysClr":
                return Pptx.hex(attr(element, "lastClr"));
            case "prstClr": {
                String name = String.valueOf(attr(element, "val"));
                return name.equals("black") ? Integer.valueOf(0xFF000000) : name.equals("white") ? Integer.valueOf(0xFFFFFFFF) : null;
            }
            case "srgbClr": {
                Integer value = Pptx.hex(attr(element, "val"));
                return value == null ? null : Pptx.transformed(value, element);
            }
            case "schemeClr": {
                String name = String.valueOf(attr(element, "val"));
                Integer base = doc.theme.containsKey(name) ? doc.theme.get(name) : Pptx.defaultScheme(name);
                return base == null ? null : Pptx.transformed(base, element);
            }
            default:
                return null;
        }
    }

    /// Перший колір серед прямих дітей (`<a:fontRef><a:schemeClr val="lt1"/></a:fontRef>`).
    static Integer colour(Pptx doc, Element holder) {
        if (holder == null) return null;
        for (Element c : children(holder, null)) {
            Integer found = colourElement(doc, c);
            if (found != null) return found;
        }
        return null;
    }

    /// Колір `a:solidFill` (з поправками).
    static Integer solid(Pptx doc, Element solidFill) {
        return solidFill == null ? null : doc.colorOf(solidFill, null);
    }

    /// Колір акценту теми з урахуванням циклу PowerPoint: після шостого ряду кольори ті самі, але темніші, потім світліші.
    static int accent(Pptx doc, int index) {
        int[] fallback = {0xFF4472C4, 0xFFED7D31, 0xFFA5A5A5, 0xFFFFC000, 0xFF5B9BD5, 0xFF70AD47};
        int slot = ((index % 6) + 6) % 6;
        Integer known = doc.theme.get("accent" + (slot + 1));
        int base = known != null ? known : fallback[slot];
        switch ((index / 6) % 4) {
            case 1: return luminance(base, 0.6, 0);
            case 2: return luminance(base, 0.8, 0.2);
            case 3: return luminance(base, 0.4, 0.6);
            default: return base;
        }
    }

    static double[] hsl(double r, double g, double b) {
        double hi = Math.max(r, Math.max(g, b)), lo = Math.min(r, Math.min(g, b)), l = (hi + lo) / 2;
        if (!(hi > lo)) return new double[] {0, 0, l};
        double d = hi - lo, s = l > 0.5 ? d / (2 - hi - lo) : d / (hi + lo), h;
        if (hi == r) h = (g - b) / d + (g < b ? 6 : 0);
        else if (hi == g) h = (b - r) / d + 2;
        else h = (r - g) / d + 4;
        return new double[] {h / 6, s, l};
    }

    private static double channel(double p, double q, double t) {
        if (t < 0) t += 1;
        if (t > 1) t -= 1;
        if (t < 1.0 / 6) return p + (q - p) * 6 * t;
        if (t < 1.0 / 2) return q;
        if (t < 2.0 / 3) return p + (q - p) * (2.0 / 3 - t) * 6;
        return p;
    }

    private static int clamp(double v) { return (int) Math.round(Math.max(0, Math.min(1, v)) * 255); }

    /// `lumMod` і `lumOff` разом — як у колірних перетворень DrawingML.
    static int luminance(int color, double mod, double off) {
        double[] v = hsl(((color >> 16) & 0xFF) / 255.0, ((color >> 8) & 0xFF) / 255.0, (color & 0xFF) / 255.0);
        double h = v[0], s = v[1], l = Math.min(1, Math.max(0, v[2] * mod + off)), r, g, b;
        if (!(s > 0)) {
            r = g = b = l;
        } else {
            double q = l < 0.5 ? l * (1 + s) : l + s - l * s, p = 2 * l - q;
            r = channel(p, q, h + 1.0 / 3);
            g = channel(p, q, h);
            b = channel(p, q, h - 1.0 / 3);
        }
        return (color & 0xFF000000) | (clamp(r) << 16) | (clamp(g) << 8) | clamp(b);
    }

    static Element parse(String text) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
        } catch (Exception e) {
            return null;
        }
    }

    // MARK: - Таблиця

    private static final class Border {
        Integer color;      // null — «без лінії»
        double width;       // EMU
        boolean explicit;

        Border(Integer color, double width, boolean explicit) {
            this.color = color;
            this.width = width;
            this.explicit = explicit;
        }

        boolean visible() { return color != null && width > 0; }
    }

    private static final class StyleLayer {
        Integer textColor;
        Boolean bold, italic;
        /// -1 — не сказано, 0 — без заливки, 1 — суцільна `fillColor`.
        int fill = -1;
        int fillColor;
        final Map<String, Border> borders = new HashMap<>();
    }

    private static Border border(Pptx doc, Element line, boolean explicit) {
        if (line == null) return null;
        double width = number(attr(line, "w"), 12700);
        if (child(line, "noFill") != null) return new Border(null, width, explicit);
        Integer color = solid(doc, child(line, "solidFill"));
        return color == null ? null : new Border(color, width, explicit);
    }

    private static StyleLayer styleLayer(Pptx doc, Element element) {
        if (element == null) return null;
        StyleLayer layer = new StyleLayer();
        Element text = child(element, "tcTxStyle");
        if (text != null) {
            if (attr(text, "b") != null) layer.bold = "on".equals(attr(text, "b"));
            if (attr(text, "i") != null) layer.italic = "on".equals(attr(text, "i"));
            layer.textColor = colour(doc, text);
            if (layer.textColor == null) layer.textColor = colour(doc, child(text, "fontRef"));
        }
        Element cell = child(element, "tcStyle");
        if (cell != null) {
            Element borders = child(cell, "tcBdr");
            if (borders != null) {
                double[] widths = {6350, 12700, 19050};
                for (Element side : children(borders, null)) {
                    String name = local(side);
                    Element line = child(side, "ln"), reference = child(side, "lnRef");
                    if (line != null) {
                        Border found = border(doc, line, false);
                        if (found != null) layer.borders.put(name, found);
                    } else if (reference != null) {
                        int index = (int) number(attr(reference, "idx"), 0);
                        Integer color = colour(doc, reference);
                        if (index <= 0) layer.borders.put(name, new Border(null, 0, false));
                        else if (color != null) layer.borders.put(name, new Border(color, widths[Math.min(index, 3) - 1], false));
                    }
                }
            }
            Element fill = child(cell, "fill"), reference = child(cell, "fillRef");
            if (fill != null) {
                Integer color = solid(doc, child(fill, "solidFill"));
                if (child(fill, "noFill") != null) layer.fill = 0;
                else if (color != null) { layer.fill = 1; layer.fillColor = color; }
            } else if (reference != null && number(attr(reference, "idx"), 0) > 0 && colour(doc, reference) != null) {
                layer.fill = 1;
                layer.fillColor = colour(doc, reference);
            }
        }
        return layer;
    }

    /// Стиль таблиці: з `ppt/tableStyles.xml`, а якщо його там немає — вбудований «Medium Style 2» (так PowerPoint
    /// малює таблицю з незаписаним стилем). Невідомий номер без запису — той самий середній стиль із акцентом 1.
    private static Map<String, StyleLayer> tableStyle(Pptx doc, String id) {
        Map<String, StyleLayer> result = new HashMap<>();
        if (id == null || id.isEmpty()) return result;
        Element root = null;
        Element list = doc.xml("ppt/tableStyles.xml");
        if (list != null) {
            for (Element style : descs(list, "tblStyle")) {
                if (id.equals(attr(style, "styleId"))) { root = style; break; }
            }
        }
        if (root == null) {
            Map<String, String> known = new HashMap<>();
            known.put("{2D5ABB26-0587-4C30-8999-92F81FD0307C}", "none");   // No Style, No Grid
            known.put("{5940675A-B579-460E-94D1-54222C63F5DA}", "grid");   // No Style, Table Grid
            known.put("{073A0DAA-6AF3-43AB-8588-CEC1D06C72B9}", "dk1");
            known.put("{21E4AEA4-8DFA-4A89-87EB-49C32662AFE0}", "accent2");
            known.put("{F5AB1C69-6EDB-4FF4-983F-18BD219EF322}", "accent3");
            known.put("{00A15C55-8517-42AA-B614-E9B94910E393}", "accent4");
            known.put("{7DF18680-E054-41AD-8BC1-D1AEF772440D}", "accent5");
            known.put("{93296810-A885-4BE3-A3E7-6D5BEEA58F35}", "accent6");
            String kind = known.containsKey(id) ? known.get(id) : "accent1";
            if (kind.equals("none")) return result;
            String xml;
            String ns = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"";
            if (kind.equals("grid")) {
                String l = line(12700, "tx1");
                xml = "<a:tblStyle " + ns + "><a:wholeTbl><a:tcTxStyle><a:schemeClr val=\"tx1\"/></a:tcTxStyle><a:tcStyle><a:tcBdr><a:left>" + l + "</a:left><a:right>" + l
                    + "</a:right><a:top>" + l + "</a:top><a:bottom>" + l + "</a:bottom><a:insideH>" + l + "</a:insideH><a:insideV>" + l
                    + "</a:insideV></a:tcBdr><a:fill><a:noFill/></a:fill></a:tcStyle></a:wholeTbl></a:tblStyle>";
            } else {
                String l12 = line(12700, "lt1"), l38 = line(38100, "lt1");
                String head = "<a:tcTxStyle b=\"on\"><a:schemeClr val=\"lt1\"/></a:tcTxStyle>";
                xml = "<a:tblStyle " + ns + ">"
                    + "<a:wholeTbl><a:tcTxStyle><a:schemeClr val=\"dk1\"/></a:tcTxStyle><a:tcStyle><a:tcBdr><a:left>" + l12 + "</a:left><a:right>" + l12 + "</a:right><a:top>" + l12
                    + "</a:top><a:bottom>" + l12 + "</a:bottom><a:insideH>" + l12 + "</a:insideH><a:insideV>" + l12 + "</a:insideV></a:tcBdr>" + fill(kind, 20000) + "</a:tcStyle></a:wholeTbl>"
                    + "<a:band1H><a:tcStyle><a:tcBdr/>" + fill(kind, 40000) + "</a:tcStyle></a:band1H><a:band1V><a:tcStyle><a:tcBdr/>" + fill(kind, 40000) + "</a:tcStyle></a:band1V>"
                    + "<a:lastCol>" + head + "<a:tcStyle><a:tcBdr/>" + fill(kind, -1) + "</a:tcStyle></a:lastCol><a:firstCol>" + head + "<a:tcStyle><a:tcBdr/>" + fill(kind, -1) + "</a:tcStyle></a:firstCol>"
                    + "<a:lastRow>" + head + "<a:tcStyle><a:tcBdr><a:top>" + l38 + "</a:top></a:tcBdr>" + fill(kind, -1) + "</a:tcStyle></a:lastRow>"
                    + "<a:firstRow>" + head + "<a:tcStyle><a:tcBdr><a:bottom>" + l38 + "</a:bottom></a:tcBdr>" + fill(kind, -1) + "</a:tcStyle></a:firstRow></a:tblStyle>";
            }
            root = parse(xml);
        }
        for (String name : new String[] {"wholeTbl", "band1H", "band2H", "band1V", "band2V", "firstCol", "lastCol", "firstRow", "lastRow"}) {
            StyleLayer layer = styleLayer(doc, child(root, name));
            if (layer != null) result.put(name, layer);
        }
        return result;
    }

    private static String line(int width, String color) {
        return "<a:ln w=\"" + width + "\"><a:solidFill><a:schemeClr val=\"" + color + "\"/></a:solidFill></a:ln>";
    }

    private static String fill(String accent, int tint) {
        return "<a:fill><a:solidFill><a:schemeClr val=\"" + accent + "\">" + (tint >= 0 ? "<a:tint val=\"" + tint + "\"/>" : "") + "</a:schemeClr></a:solidFill></a:fill>";
    }

    private static final class Layered {
        final StyleLayer layer;
        final String scope;   // whole, row, col

        Layered(StyleLayer layer, String scope) {
            this.layer = layer;
            this.scope = scope;
        }
    }

    private static boolean flag(Element properties, String name) {
        String value = attr(properties, name);
        return "1".equals(value) || "true".equals(value);
    }

    private static Border pick(Border first, Border second) {
        if (first == null) return second;
        if (second == null) return first;
        if (first.explicit != second.explicit) return first.explicit ? first : second;
        if (first.visible() != second.visible()) return first.visible() ? first : second;
        return first.width > second.width ? first : second;
    }

    private static void buildTable(Pptx doc, Element table, Builder b) {
        List<Double> columns = new ArrayList<>();
        Element grid = child(table, "tblGrid");
        for (Element col : children(grid, "gridCol")) columns.add(number(attr(col, "w"), 0));
        List<Element> rows = children(table, "tr");
        if (columns.isEmpty() || rows.isEmpty()) return;
        int nr = rows.size(), nc = columns.size();
        double[] xs = new double[nc + 1], ys = new double[nr + 1];
        for (int c = 0; c < nc; c++) xs[c + 1] = xs[c] + columns.get(c);
        for (int r = 0; r < nr; r++) ys[r + 1] = ys[r] + number(attr(rows.get(r), "h"), 0);

        Element properties = child(table, "tblPr");
        Element styleId = child(properties, "tableStyleId");
        Map<String, StyleLayer> style = tableStyle(doc, styleId == null ? null : styleId.getTextContent().trim());
        boolean firstRow = flag(properties, "firstRow"), lastRow = flag(properties, "lastRow"), firstCol = flag(properties, "firstCol"),
            lastCol = flag(properties, "lastCol"), bandRow = flag(properties, "bandRow"), bandCol = flag(properties, "bandCol");

        // Клітинки сіткою: `tc` кожного рядка по порядку — стовпець за стовпцем (продовження злиття теж є в файлі).
        Element[][] cells = new Element[nr][nc];
        for (int r = 0; r < nr; r++) {
            List<Element> tcs = children(rows.get(r), "tc");
            for (int c = 0; c < nc; c++) cells[r][c] = c < tcs.size() ? tcs.get(c) : null;
        }
        // Якому злиттю належить клітинка: (рядок, стовпець) початкової; розміри початкової.
        int[][] originR = new int[nr][nc], originC = new int[nr][nc], spanRows = new int[nr][nc], spanCols = new int[nr][nc];
        for (int r = 0; r < nr; r++) for (int c = 0; c < nc; c++) { originR[r][c] = r; originC[r][c] = c; spanRows[r][c] = 1; spanCols[r][c] = 1; }
        for (int r = 0; r < nr; r++) {
            for (int c = 0; c < nc; c++) {
                Element tc = cells[r][c];
                if (tc == null || "1".equals(attr(tc, "hMerge")) || "1".equals(attr(tc, "vMerge"))) continue;
                int gridSpan = Math.max(1, (int) number(attr(tc, "gridSpan"), 1)), rowSpan = Math.max(1, (int) number(attr(tc, "rowSpan"), 1));
                spanRows[r][c] = Math.min(rowSpan, nr - r);
                spanCols[r][c] = Math.min(gridSpan, nc - c);
                for (int rr = r; rr < Math.min(nr, r + rowSpan); rr++) {
                    for (int cc = c; cc < Math.min(nc, c + gridSpan); cc++) {
                        if (rr != r || cc != c) { originR[rr][cc] = r; originC[rr][cc] = c; }
                    }
                }
            }
        }

        @SuppressWarnings("unchecked")
        Map<String, Border>[][] gridBorders = new Map[nr][nc];
        @SuppressWarnings("unchecked")
        Map<String, Border>[][] ownBorders = new Map[nr][nc];
        List<Pptx.Shape> bodies = new ArrayList<>();

        for (int r = 0; r < nr; r++) {
            for (int c = 0; c < nc; c++) {
                // Стиль клітинки: шари від нижнього до верхнього.
                List<Layered> list = new ArrayList<>();
                if (style.containsKey("wholeTbl")) list.add(new Layered(style.get("wholeTbl"), "whole"));
                if (bandCol) {
                    int first = firstCol ? 1 : 0, last = lastCol ? 1 : 0;
                    if (c >= first && c < nc - last) {
                        StyleLayer layer = style.get((c - first) % 2 == 0 ? "band1V" : "band2V");
                        if (layer != null) list.add(new Layered(layer, "col"));
                    }
                }
                if (bandRow) {
                    int first = firstRow ? 1 : 0, last = lastRow ? 1 : 0;
                    if (r >= first && r < nr - last) {
                        StyleLayer layer = style.get((r - first) % 2 == 0 ? "band1H" : "band2H");
                        if (layer != null) list.add(new Layered(layer, "row"));
                    }
                }
                if (firstCol && c == 0 && style.containsKey("firstCol")) list.add(new Layered(style.get("firstCol"), "col"));
                if (lastCol && c == nc - 1 && style.containsKey("lastCol")) list.add(new Layered(style.get("lastCol"), "col"));
                if (firstRow && r == 0 && style.containsKey("firstRow")) list.add(new Layered(style.get("firstRow"), "row"));
                if (lastRow && r == nr - 1 && style.containsKey("lastRow")) list.add(new Layered(style.get("lastRow"), "row"));

                // Межі клітинки зі стилю: чотири сторони.
                Map<String, Border> sides = new HashMap<>();
                boolean atLeft = c == 0, atRight = c == nc - 1, atTop = r == 0, atBottom = r == nr - 1;
                for (Layered item : list) {
                    String left, right, top, bottom;
                    if (item.scope.equals("row")) {
                        left = atLeft ? "left" : "insideV"; right = atRight ? "right" : "insideV"; top = "top"; bottom = "bottom";
                    } else if (item.scope.equals("col")) {
                        left = "left"; right = "right"; top = atTop ? "top" : "insideH"; bottom = atBottom ? "bottom" : "insideH";
                    } else {
                        left = atLeft ? "left" : "insideV"; right = atRight ? "right" : "insideV"; top = atTop ? "top" : "insideH"; bottom = atBottom ? "bottom" : "insideH";
                    }
                    String[][] picks = {{"left", left}, {"right", right}, {"top", top}, {"bottom", bottom}};
                    for (String[] pickOne : picks) {
                        Border found = item.layer.borders.get(pickOne[1]);
                        if (found != null) sides.put(pickOne[0], found);
                    }
                }
                ownBorders[r][c] = new HashMap<>();
                // Свої межі клітинки (`a:tcPr/a:lnL…`) сильніші за стильові.
                Element tcPr = cells[r][c] == null ? null : child(cells[r][c], "tcPr");
                if (tcPr != null) {
                    String[][] tags = {{"lnL", "left"}, {"lnR", "right"}, {"lnT", "top"}, {"lnB", "bottom"}};
                    for (String[] tag : tags) {
                        Border own = border(doc, child(tcPr, tag[0]), true);
                        if (own != null) { sides.put(tag[1], own); ownBorders[r][c].put(tag[1], own); }
                    }
                }
                gridBorders[r][c] = sides;

                // Заливка й текст — з початкової клітинки злиття.
                Element tc = cells[r][c];
                if (originR[r][c] != r || originC[r][c] != c || tc == null) continue;
                Integer fill = null;
                Pptx.Fill gradient = null;
                if (tcPr != null && child(tcPr, "noFill") != null) fill = null;
                else if (tcPr != null && child(tcPr, "solidFill") != null) fill = solid(doc, child(tcPr, "solidFill"));
                else if (tcPr != null && child(tcPr, "gradFill") != null && (gradient = doc.gradient(child(tcPr, "gradFill"), null)) != null) { /* перехід */ }
                else {
                    for (Layered item : list) {
                        if (item.layer.fill == 1) fill = item.layer.fillColor;
                        else if (item.layer.fill == 0) fill = null;
                    }
                }
                Pptx.TextBase base = new Pptx.TextBase();
                for (Layered item : list) {
                    if (item.layer.textColor != null) base.color = item.layer.textColor;
                    if (item.layer.bold != null) base.bold = item.layer.bold;
                    if (item.layer.italic != null) base.italic = item.layer.italic;
                }
                List<Pptx.Para> paragraphs = doc.paragraphs(tc, null, null, base);
                boolean hasText = false;
                for (Pptx.Para p : paragraphs) for (Pptx.Run run : p.runs) if (!run.text.isEmpty()) hasText = true;
                if (fill == null && gradient == null && !hasText) continue;

                Pptx.Shape s = b.base(xs[c], ys[r], xs[c + spanCols[r][c]] - xs[c], ys[r + spanRows[r][c]] - ys[r]);
                if (hasText) s.paragraphs = paragraphs;
                if (fill != null) {
                    s.fill.kind = Pptx.FILL_SOLID;
                    s.fill.color = fill;
                } else if (gradient != null) {
                    s.fill = gradient;
                }
                String anchor = attr(tcPr, "anchor");
                s.anchor = "ctr".equals(anchor) ? "center" : "b".equals(anchor) ? "bottom" : "top";
                s.insets = new float[] {
                    (float) (number(attr(tcPr, "marL"), 91440) / doc.canvasW), (float) (number(attr(tcPr, "marT"), 45720) / doc.canvasH),
                    (float) (number(attr(tcPr, "marR"), 91440) / doc.canvasW), (float) (number(attr(tcPr, "marB"), 45720) / doc.canvasH)};
                bodies.add(s);
            }
        }
        b.shapes.addAll(bodies);

        // У злитої клітинки межі записано на початковій: вони лежать на всьому зовнішньому краї злиття,
        // а не лише на першому стовпці чи рядку.
        for (int r = 0; r < nr; r++) {
            for (int c = 0; c < nc; c++) {
                int sr = originR[r][c], sc = originC[r][c];
                if (sr == r && sc == c) continue;
                Map<String, Border> own = ownBorders[sr][sc];
                boolean[] edges = {r == sr, r == sr + spanRows[sr][sc] - 1, c == sc, c == sc + spanCols[sr][sc] - 1};
                String[] names = {"top", "bottom", "left", "right"};
                for (int i = 0; i < 4; i++) {
                    if (edges[i] && !ownBorders[r][c].containsKey(names[i]) && own.containsKey(names[i])) gridBorders[r][c].put(names[i], own.get(names[i]));
                }
            }
        }

        // Межі поверх заливок. Спільну межу двох клітинок обирає та, що своя, видима, товстіша (за рівності — друга).
        for (int r = 0; r <= nr; r++) {
            for (int c = 0; c < nc; c++) {
                Border above = r > 0 ? gridBorders[r - 1][c].get("bottom") : null;
                Border below = r < nr ? gridBorders[r][c].get("top") : null;
                if (r > 0 && r < nr && originR[r - 1][c] == originR[r][c] && originC[r - 1][c] == originC[r][c]) continue;
                Border edge = pick(above, below);
                if (edge == null || !edge.visible()) continue;
                b.line(xs[c], ys[r], xs[c + 1], ys[r], edge.color, edge.width, edge.width / 2);
            }
        }
        for (int c = 0; c <= nc; c++) {
            for (int r = 0; r < nr; r++) {
                Border before = c > 0 ? gridBorders[r][c - 1].get("right") : null;
                Border after = c < nc ? gridBorders[r][c].get("left") : null;
                if (c > 0 && c < nc && originR[r][c - 1] == originR[r][c] && originC[r][c - 1] == originC[r][c]) continue;
                Border edge = pick(before, after);
                if (edge == null || !edge.visible()) continue;
                b.line(xs[c], ys[r], xs[c], ys[r + 1], edge.color, edge.width, edge.width / 2);
            }
        }
    }

    // MARK: - SmartArt

    private static void buildDiagram(Pptx doc, Element ids, Pptx.Part part, Builder b) {
        String dataId = attrEnding(ids, ":dm");
        if (dataId == null || part.relations.get(dataId) == null) return;
        String dataPart = resolve(part.relations.get(dataId), part.name);
        Element model = doc.xml(dataPart);
        // Запасний малюнок: у моделі даних `dsp:dataModelExt relId` указує на зв'язок слайда з `drawingN.xml`.
        Element extension = model == null ? null : desc(model, "dataModelExt");
        String relId = attr(extension, "relId");
        if (relId != null && part.relations.get(relId) != null) {
            String drawingPart = resolve(part.relations.get(relId), part.name);
            Element root = doc.xml(drawingPart);
            Element tree = child(root, "spTree");
            if (tree != null) {
                Pptx.Part drawing = new Pptx.Part();
                drawing.root = root;
                drawing.name = drawingPart;
                drawing.relations = doc.relations(drawingPart);
                buildDrawing(doc, tree, drawing, b);
                if (!b.shapes.isEmpty()) return;
            }
        }
        if (model != null) buildDiagramFallback(doc, model, b);
    }

    /// Параметри заготовки `a:avLst`: `adj1` → 50000.
    private static Map<String, Double> adjustments(Element geometry) {
        Map<String, Double> result = new HashMap<>();
        for (Element guide : children(child(geometry, "avLst"), null)) {
            String formula = attr(guide, "fmla") == null ? "" : attr(guide, "fmla");
            if (formula.startsWith("val ") && attr(guide, "name") != null) {
                try {
                    result.put(attr(guide, "name"), Double.parseDouble(formula.substring(4).trim()));
                } catch (NumberFormatException ignored) { }
            }
        }
        return result;
    }

    private static double adj(Map<String, Double> adjust, String name, double fallback) {
        Double value = adjust.get(name);
        return value == null ? fallback : value;
    }

    private static void buildDrawing(Pptx doc, Element tree, Pptx.Part part, Builder b) {
        for (Element node : children(tree, null)) {
            switch (local(node)) {
                case "sp": case "cxnSp": case "pic":
                    buildDrawingShape(doc, node, part, b);
                    break;
                case "grpSp":
                    buildDrawing(doc, node, part, b);
                    break;
                default:
                    break;
            }
        }
    }

    private static double[] rectangle(Element xfrm) {
        Element off = child(xfrm, "off"), ext = child(xfrm, "ext");
        if (off == null || ext == null || attr(off, "x") == null || attr(off, "y") == null || attr(ext, "cx") == null || attr(ext, "cy") == null) return null;
        return new double[] {number(attr(off, "x"), 0), number(attr(off, "y"), 0), number(attr(ext, "cx"), 0), number(attr(ext, "cy"), 0)};
    }

    /// Заготовки, яких ми не вміємо малювати (дуги й вигнуті стрілки циклів): краще нічого, ніж прямокутник.
    private static final Set<String> SKIPPED = new HashSet<>(java.util.Arrays.asList(
        "circularArrow", "blockArc", "arc", "curvedRightArrow", "curvedLeftArrow", "curvedUpArrow", "curvedDownArrow",
        "leftCircularArrow", "leftRightCircularArrow", "swooshArrow", "uturnArrow", "curvedConnector2"));

    private static void buildDrawingShape(Pptx doc, Element node, Pptx.Part part, Builder b) {
        Element spPr = child(node, "spPr");
        Element xfrm = child(spPr, "xfrm");
        double[] local = xfrm == null ? null : rectangle(xfrm);
        if (local == null || local[2] < 0 || local[3] < 0) return;
        float rotation = (float) (number(attr(xfrm, "rot"), 0) / 60000.0);
        boolean flipH = "1".equals(attr(xfrm, "flipH")), flipV = "1".equals(attr(xfrm, "flipV"));
        Element geometry = child(spPr, "prstGeom");
        String preset = geometry == null || attr(geometry, "prst") == null ? "rect" : attr(geometry, "prst");
        Element style = child(node, "style");

        // Заливка: власна в spPr, інакше з посилання стилю (`fillRef`).
        Pptx.Fill fill = new Pptx.Fill();
        Element blip = desc(spPr, "blip");
        Element fillRef = child(style, "fillRef");
        if (child(spPr, "noFill") != null) {
            // без заливки
        } else if (child(spPr, "solidFill") != null && solid(doc, child(spPr, "solidFill")) != null) {
            fill.kind = Pptx.FILL_SOLID;
            fill.color = solid(doc, child(spPr, "solidFill"));
        } else if (child(spPr, "gradFill") != null && doc.gradient(child(spPr, "gradFill"), null) != null) {
            fill = doc.gradient(child(spPr, "gradFill"), null);
        } else if (blip != null && attrEnding(blip, ":embed") != null && part.relations.get(attrEnding(blip, ":embed")) != null) {
            fill.kind = Pptx.FILL_PICTURE;
            fill.part = resolve(part.relations.get(attrEnding(blip, ":embed")), part.name);
        } else if (fillRef != null && number(attr(fillRef, "idx"), 0) > 0 && colour(doc, fillRef) != null) {
            fill.kind = Pptx.FILL_SOLID;
            fill.color = colour(doc, fillRef);
        }

        // Обведення: `a:ln` у spPr, інакше `lnRef` стилю.
        Integer strokeColor = null;
        double strokeWidth = 0;
        Element line = child(spPr, "ln"), lnRef = child(style, "lnRef");
        if (line != null) {
            if (child(line, "noFill") == null) {
                strokeWidth = number(attr(line, "w"), 12700);
                if (child(line, "solidFill") != null) strokeColor = solid(doc, child(line, "solidFill"));
                else if (lnRef != null) strokeColor = colour(doc, lnRef);
            }
        } else if (lnRef != null && number(attr(lnRef, "idx"), 0) > 0) {
            int index = (int) number(attr(lnRef, "idx"), 0);
            strokeColor = colour(doc, lnRef);
            strokeWidth = new double[] {6350, 12700, 19050}[Math.min(index, 3) - 1];
        }

        Map<String, Double> adjust = adjustments(geometry);
        int outline = Pptx.RECT;
        float[] points = null;
        boolean closed = true;
        switch (preset) {
            case "rect": case "flowChartProcess":
                outline = Pptx.RECT;
                break;
            case "roundRect": case "round1Rect": case "round2SameRect": case "round2DiagRect": case "snip1Rect": case "snip2SameRect": case "snipRoundRect":
                outline = Pptx.ROUND;
                break;
            case "ellipse": case "flowChartConnector":
                outline = Pptx.ELLIPSE;
                break;
            case "line": case "straightConnector1": case "bentConnector2": case "curvedConnector3":
                outline = Pptx.LINE;
                break;
            case "bentConnector3": {
                outline = Pptx.POLYGON;
                closed = false;
                float middle = (float) (adj(adjust, "adj1", 50000) / 100000.0);
                points = new float[] {0, 0, middle, 0, middle, 1, 1, 1};
                break;
            }
            default: {
                float[] found = presetPolygon(preset, local[2], local[3], adjust);
                if (found != null) {
                    outline = Pptx.POLYGON;
                    points = found;
                } else if (SKIPPED.contains(preset)) {
                    fill = new Pptx.Fill();
                    strokeColor = null;
                }
                break;
            }
        }

        // Текст: у власному прямокутнику `txXfrm` (він може відрізнятися від форми — у стрілок і шевронів), інакше у формі.
        List<Pptx.Para> paragraphs = new ArrayList<>();
        float[] insets = null;
        String anchor = "top";
        double[] textRect = null;
        Element body = child(node, "txBody");
        if (body != null) {
            Pptx.TextBase base = new Pptx.TextBase();
            base.color = colour(doc, child(style, "fontRef"));
            paragraphs = doc.paragraphs(node, null, null, base);
            boolean any = false;
            for (Pptx.Para p : paragraphs) for (Pptx.Run run : p.runs) if (!run.text.isEmpty()) any = true;
            if (!any) paragraphs = new ArrayList<>();
            Element properties = child(body, "bodyPr");
            if (properties != null) {
                insets = new float[] {
                    (float) (number(attr(properties, "lIns"), 91440) / doc.canvasW), (float) (number(attr(properties, "tIns"), 45720) / doc.canvasH),
                    (float) (number(attr(properties, "rIns"), 91440) / doc.canvasW), (float) (number(attr(properties, "bIns"), 45720) / doc.canvasH)};
                String a = attr(properties, "anchor");
                anchor = "ctr".equals(a) ? "center" : "b".equals(a) ? "bottom" : "top";
            }
            Element txXfrm = child(node, "txXfrm");
            textRect = txXfrm == null ? null : rectangle(txXfrm);
        }

        boolean carriesText = !paragraphs.isEmpty();
        Pptx.Shape shape = b.base(local[0], local[1], local[2], local[3]);
        shape.fill = fill;
        shape.strokeColor = strokeColor;
        shape.strokeWidth = strokeColor == null ? 0 : b.lineWidth(strokeWidth);
        shape.outline = outline;
        shape.points = points;
        shape.closed = closed;
        shape.rotation = rotation;
        shape.flipH = flipH;
        shape.flipV = flipV;
        shape.anchor = anchor;
        if (carriesText && textRect == null) {
            shape.paragraphs = paragraphs;
            shape.insets = insets;
        }
        if (!(fill.kind == Pptx.FILL_NONE && strokeColor == null && shape.paragraphs.isEmpty())) b.shapes.add(shape);

        if (carriesText && textRect != null) {
            Pptx.Shape text = b.base(textRect[0], textRect[1], textRect[2], textRect[3]);
            text.paragraphs = paragraphs;
            text.rotation = (float) (number(attr(child(node, "txXfrm"), "rot"), 0) / 60000.0);
            text.anchor = anchor;
            text.insets = insets;
            b.shapes.add(text);
        }
    }

    /// Вершини заготовок у частках рамки (0…1) — лише прямі: стрілки, шеврони, трикутники, ромб, шестикутник, плюс.
    static float[] presetPolygon(String preset, double width, double height, Map<String, Double> adjust) {
        double shortSide = Math.min(width, height);
        if (!(width > 0 && height > 0)) return null;
        switch (preset) {
            case "triangle": {
                double apex = adj(adjust, "adj", 50000) / 100000;
                return f(apex, 0, 1, 1, 0, 1);
            }
            case "rtTriangle":
                return f(0, 0, 1, 1, 0, 1);
            case "diamond":
                return f(0.5, 0, 1, 0.5, 0.5, 1, 0, 0.5);
            case "parallelogram": {
                double shift = Math.min(width * 2 / 3, shortSide * adj(adjust, "adj", 25000) / 100000) / width;
                return f(shift, 0, 1, 0, 1 - shift, 1, 0, 1);
            }
            case "trapezoid": {
                double shift = shortSide * adj(adjust, "adj", 25000) / 100000 / width;
                return f(shift, 0, 1 - shift, 0, 1, 1, 0, 1);
            }
            case "homePlate": {
                double head = Math.min(1, shortSide * adj(adjust, "adj", 50000) / 100000 / width);
                return f(0, 0, 1 - head, 0, 1, 0.5, 1 - head, 1, 0, 1);
            }
            case "chevron": {
                double head = Math.min(1, shortSide * adj(adjust, "adj", 50000) / 100000 / width);
                return f(0, 0, 1 - head, 0, 1, 0.5, 1 - head, 1, 0, 1, head, 0.5);
            }
            case "rightArrow": case "leftArrow": {
                double shaft = adj(adjust, "adj1", 50000) / 100000;
                double head = Math.min(1, shortSide * adj(adjust, "adj2", 50000) / 100000 / width);
                double top = 0.5 - shaft / 2, bottom = 0.5 + shaft / 2;
                float[] right = f(0, top, 1 - head, top, 1 - head, 0, 1, 0.5, 1 - head, 1, 1 - head, bottom, 0, bottom);
                if (preset.equals("rightArrow")) return right;
                for (int i = 0; i < right.length; i += 2) right[i] = 1 - right[i];
                return right;
            }
            case "upArrow": case "downArrow": {
                double shaft = adj(adjust, "adj1", 50000) / 100000;
                double head = Math.min(1, shortSide * adj(adjust, "adj2", 50000) / 100000 / height);
                double left = 0.5 - shaft / 2, right = 0.5 + shaft / 2;
                float[] down = f(left, 0, right, 0, right, 1 - head, 1, 1 - head, 0.5, 1, 0, 1 - head, left, 1 - head);
                if (preset.equals("downArrow")) return down;
                for (int i = 1; i < down.length; i += 2) down[i] = 1 - down[i];
                return down;
            }
            case "leftRightArrow": {
                double shaft = adj(adjust, "adj1", 50000) / 100000;
                double head = Math.min(0.5, shortSide * adj(adjust, "adj2", 50000) / 100000 / width);
                double top = 0.5 - shaft / 2, bottom = 0.5 + shaft / 2;
                return f(0, 0.5, head, 0, head, top, 1 - head, top, 1 - head, 0, 1, 0.5, 1 - head, 1, 1 - head, bottom, head, bottom, head, 1);
            }
            case "hexagon": {
                double shift = Math.min(0.5, shortSide * adj(adjust, "adj", 25000) / 100000 / width);
                return f(shift, 0, 1 - shift, 0, 1, 0.5, 1 - shift, 1, shift, 1, 0, 0.5);
            }
            case "plus": case "mathPlus": {
                double arm = Math.min(0.5, adj(adjust, "adj", 25000) / 100000);
                return f(arm, 0, 1 - arm, 0, 1 - arm, arm, 1, arm, 1, 1 - arm, 1 - arm, 1 - arm, 1 - arm, 1, arm, 1, arm, 1 - arm, 0, 1 - arm, 0, arm, arm, arm);
            }
            case "pentagon": {
                float[] out = new float[10];
                for (int i = 0; i < 5; i++) {
                    double angle = -Math.PI / 2 + i * 2 * Math.PI / 5;
                    out[i * 2] = (float) (0.5 + 0.5 * Math.cos(angle));
                    out[i * 2 + 1] = (float) (0.5 + 0.5 * Math.sin(angle));
                }
                return out;
            }
            default:
                return null;
        }
    }

    private static float[] f(double... values) {
        float[] out = new float[values.length];
        for (int i = 0; i < values.length; i++) out[i] = (float) values[i];
        return out;
    }

    /// SmartArt без знімка: ряд блоків із текстами вузлів моделі даних (у довшу сторону рамки).
    private static void buildDiagramFallback(Pptx doc, Element model, Builder b) {
        List<String> items = new ArrayList<>();
        for (Element point : descs(model, "pt")) {
            String type = attr(point, "type") == null ? "node" : attr(point, "type");
            if (!type.equals("node")) continue;
            StringBuilder text = new StringBuilder();
            Element t = child(point, "t");
            if (t != null) for (Element piece : descs(t, "t")) text.append(piece.getTextContent());
            if (text.length() > 0) items.add(text.toString());
        }
        if (items.isEmpty()) return;
        double count = items.size();
        boolean horizontal = b.width >= b.height;
        double gap = 0.2;
        for (int index = 0; index < items.size(); index++) {
            double x, y, w, h;
            if (horizontal) {
                w = b.width / (count + gap * (count - 1));
                h = Math.min(b.height, w * 0.9);
                x = index * w * (1 + gap);
                y = (b.height - h) / 2;
            } else {
                h = b.height / (count + gap * (count - 1));
                w = Math.min(b.width, h * 3);
                x = (b.width - w) / 2;
                y = index * h * (1 + gap);
            }
            Pptx.Shape s = b.base(x, y, w, h);
            s.fill.kind = Pptx.FILL_SOLID;
            s.fill.color = accent(doc, 0);
            s.outline = Pptx.ROUND;
            Pptx.Para para = new Pptx.Para();
            para.align = "center";
            Pptx.Run run = new Pptx.Run();
            run.text = items.get(index);
            run.size = 20;
            run.color = 0xFFFFFFFF;
            run.font = doc.minorFont;
            para.runs.add(run);
            s.paragraphs = new ArrayList<>();
            s.paragraphs.add(para);
            s.anchor = "center";
            b.shapes.add(s);
        }
    }
}
