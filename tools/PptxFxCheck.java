package ua.church.slovo.android;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Element;

/// Перевірка розбору ефектів презентації на комп'ютері, без Android: PptxFx не торкається нічого з Android,
/// тож його можна гнати звичайною Java. Ті самі числа, що й у самоперевірці «презентація-ефекти» для Mac
/// (поява посередині 0,5; виліт зліва −0,74 → −0,37 → 0), плюс перехід і звук зі справжнього файла.
///
///   tools/pptx-fx-check.sh [шлях до .pptx]
///
/// Пробна презентація — не файл, а XML слайдів у цьому ж файлі (як на Mac: чужих файлів у самоперевірці немає).
public final class PptxFxCheck {

    static int failed;
    static int passed;

    static void check(String name, boolean ok, String detail) {
        System.out.println((ok ? "  ✅ " : "  ❌ ") + name + " — " + detail);
        if (ok) passed++;
        else failed++;
    }

    static Element parse(String xml) throws Exception {
        return DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
    }

    static final String NS = "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" "
        + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" "
        + "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\" "
        + "xmlns:p14=\"http://schemas.microsoft.com/office/powerpoint/2010/main\" "
        + "xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\" "
        + "xmlns:p159=\"http://schemas.microsoft.com/office/powerpoint/2015/09/main\"";

    static String tree(String body, String tail) {
        return "<p:sld " + NS + "><p:cSld><p:spTree>" + body + "</p:spTree></p:cSld>" + tail + "</p:sld>";
    }

    static String timing(String steps, String media) {
        return "<p:timing><p:tnLst><p:par><p:cTn id=\"1\" dur=\"indefinite\" restart=\"never\" nodeType=\"tmRoot\"><p:childTnLst>"
            + "<p:seq concurrent=\"1\" nextAc=\"seek\"><p:cTn id=\"2\" dur=\"indefinite\" nodeType=\"mainSeq\"><p:childTnLst>"
            + steps + "</p:childTnLst></p:cTn></p:seq>" + media + "</p:childTnLst></p:cTn></p:par></p:tnLst></p:timing>";
    }

    static final String FADE = "<p:par><p:cTn id=\"3\" fill=\"hold\"><p:stCondLst><p:cond delay=\"indefinite\"/></p:stCondLst><p:childTnLst>"
        + "<p:par><p:cTn id=\"4\" fill=\"hold\"><p:stCondLst><p:cond delay=\"0\"/></p:stCondLst><p:childTnLst>"
        + "<p:par><p:cTn id=\"5\" presetID=\"10\" presetClass=\"entr\" presetSubtype=\"0\" fill=\"hold\" nodeType=\"clickEffect\">"
        + "<p:stCondLst><p:cond delay=\"0\"/></p:stCondLst><p:childTnLst>"
        + "<p:set><p:cBhvr><p:cTn id=\"6\" dur=\"1\" fill=\"hold\"><p:stCondLst><p:cond delay=\"0\"/></p:stCondLst></p:cTn>"
        + "<p:tgtEl><p:spTgt spid=\"4\"/></p:tgtEl><p:attrNameLst><p:attrName>style.visibility</p:attrName></p:attrNameLst></p:cBhvr>"
        + "<p:to><p:strVal val=\"visible\"/></p:to></p:set>"
        + "<p:animEffect transition=\"in\" filter=\"fade\"><p:cBhvr><p:cTn id=\"7\" dur=\"500\"/>"
        + "<p:tgtEl><p:spTgt spid=\"4\"/></p:tgtEl></p:cBhvr></p:animEffect>"
        + "</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>";

    static final String FLY = "<p:par><p:cTn id=\"8\" fill=\"hold\"><p:stCondLst><p:cond delay=\"indefinite\"/></p:stCondLst><p:childTnLst>"
        + "<p:par><p:cTn id=\"9\" fill=\"hold\"><p:stCondLst><p:cond delay=\"0\"/></p:stCondLst><p:childTnLst>"
        + "<p:par><p:cTn id=\"10\" presetID=\"2\" presetClass=\"entr\" presetSubtype=\"8\" fill=\"hold\" nodeType=\"clickEffect\">"
        + "<p:stCondLst><p:cond delay=\"0\"/></p:stCondLst><p:childTnLst>"
        + "<p:set><p:cBhvr><p:cTn id=\"11\" dur=\"1\" fill=\"hold\"><p:stCondLst><p:cond delay=\"0\"/></p:stCondLst></p:cTn>"
        + "<p:tgtEl><p:spTgt spid=\"5\"/></p:tgtEl><p:attrNameLst><p:attrName>style.visibility</p:attrName></p:attrNameLst></p:cBhvr>"
        + "<p:to><p:strVal val=\"visible\"/></p:to></p:set>"
        + "<p:anim calcmode=\"lin\" valueType=\"num\"><p:cBhvr additive=\"base\"><p:cTn id=\"12\" dur=\"500\" fill=\"hold\"/>"
        + "<p:tgtEl><p:spTgt spid=\"5\"/></p:tgtEl><p:attrNameLst><p:attrName>ppt_x</p:attrName></p:attrNameLst></p:cBhvr>"
        + "<p:tavLst><p:tav tm=\"0\"><p:val><p:strVal val=\"0-#ppt_w/2\"/></p:val></p:tav>"
        + "<p:tav tm=\"100000\"><p:val><p:strVal val=\"#ppt_x\"/></p:val></p:tav></p:tavLst></p:anim>"
        + "</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>";

    static final String PLAY = "<p:par><p:cTn id=\"3\" fill=\"hold\"><p:stCondLst><p:cond delay=\"indefinite\"/><p:cond evt=\"onBegin\" delay=\"0\"><p:tn val=\"2\"/></p:cond></p:stCondLst><p:childTnLst>"
        + "<p:par><p:cTn id=\"4\" fill=\"hold\"><p:stCondLst><p:cond delay=\"0\"/></p:stCondLst><p:childTnLst>"
        + "<p:par><p:cTn id=\"5\" presetID=\"1\" presetClass=\"mediacall\" presetSubtype=\"0\" fill=\"hold\" nodeType=\"afterEffect\">"
        + "<p:stCondLst><p:cond delay=\"0\"/></p:stCondLst><p:childTnLst>"
        + "<p:cmd type=\"call\" cmd=\"playFrom(0.0)\"><p:cBhvr><p:cTn id=\"6\" dur=\"1\" fill=\"hold\"/><p:tgtEl><p:spTgt spid=\"6\"/></p:tgtEl></p:cBhvr></p:cmd>"
        + "</p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par></p:childTnLst></p:cTn></p:par>";

    static final String AUDIO = "<p:audio><p:cMediaNode vol=\"50000\" numSld=\"5\" showWhenStopped=\"0\"><p:cTn id=\"20\" repeatCount=\"indefinite\" "
        + "fill=\"hold\" display=\"0\"><p:stCondLst><p:cond delay=\"indefinite\"/></p:stCondLst></p:cTn>"
        + "<p:tgtEl><p:spTgt spid=\"6\"/></p:tgtEl></p:cMediaNode></p:audio>";

    static Map<Integer, double[]> frames() {
        // 12192000 × 6858000: «Текст» (id 4) і «Виліт» (id 5) з Mac-проби.
        Map<Integer, double[]> frames = new HashMap<>();
        frames.put(4, new double[] {1219200 / 12192000.0, 2300000 / 6858000.0, 9753600 / 12192000.0, 1400000 / 6858000.0});
        frames.put(5, new double[] {3000000 / 12192000.0, 4300000 / 6858000.0, 6000000 / 12192000.0, 1500000 / 6858000.0});
        return frames;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("PptxFx: розбір і стан (без Android)");
        Element one = parse(tree("", timing(FADE + FLY, "")));
        PptxFx.Timeline timeline = PptxFx.readTimeline(one);
        check("Кроки анімації розібрано", timeline.steps.size() == 2 && timeline.initiallyHidden.size() == 2
            && timeline.initiallyHidden.contains(4) && timeline.initiallyHidden.contains(5),
            "кроків " + timeline.steps.size() + " (чекали 2), сховано до ефекту " + timeline.initiallyHidden);

        Element two = parse(tree("", "<p:transition spd=\"med\" p14:dur=\"600\"><p:push dir=\"u\"/></p:transition>"));
        Element three = parse(tree("", "<mc:AlternateContent><mc:Choice Requires=\"p159\"><p:transition spd=\"slow\" p14:dur=\"1000\"><p159:morph option=\"byObject\"/></p:transition></mc:Choice>"
            + "<mc:Fallback><p:transition spd=\"slow\"><p:fade/></p:transition></mc:Fallback></mc:AlternateContent>"));
        PptxFx.Transition push = PptxFx.readTransition(two), morph = PptxFx.readTransition(three);
        check("Перехід слайда розібрано", push.kind == PptxFx.Transition.PUSH && Math.abs(push.duration - 0.6) < 0.01
            && push.side == PptxFx.BOTTOM && morph.kind == PptxFx.Transition.MORPH && Math.abs(morph.duration - 1.0) < 0.01
            && PptxFx.readTransition(one).isInstant(),
            "слайд 2: push " + push.duration + " с, з боку " + push.side + " (чекали низ " + PptxFx.BOTTOM + "); слайд 3: morph " + morph.duration + " с");

        Element four = parse(tree("", timing(PLAY, AUDIO)));
        PptxFx.Timeline sound = PptxFx.readTimeline(four);
        PptxFx.MediaNode node = sound.media.isEmpty() ? null : sound.media.get(0);
        check("Вставлений звук знайдено", node != null && node.slides == 5 && node.shapeId == 6 && Math.abs(node.volume - 0.5) < 1e-9
            && node.loops && node.hiddenInShow && !node.showWhenStopped && !sound.steps.isEmpty() && sound.steps.get(0).automatic
            && sound.steps.get(0).behaviors.get(0).action.type == PptxFx.Action.MEDIA
            && sound.steps.get(0).behaviors.get(0).action.text.equals("playFrom(0.0)"),
            node == null ? "вузла немає" : "звук: фігура " + node.shapeId + ", numSld " + node.slides + ", гучність " + node.volume + ", перший крок автоматичний: " + sound.steps.get(0).automatic);

        // Ролик не ховається display="0" (це лише для значка звуку).
        PptxFx.Timeline movie = PptxFx.readTimeline(parse(tree("", timing(PLAY.replace("spid=\"6\"", "spid=\"7\""), AUDIO.replace("audio", "video").replace("spid=\"6\"", "spid=\"7\"")))));
        check("Ролик не ховається display=0, значок звуку — ховається", movie.media.size() == 1 && !movie.media.get(0).hiddenInShow && node != null && node.hiddenInShow
            && movie.hiddenMedia().isEmpty() && sound.hiddenMedia().size() == 1,
            "ролик схований: " + (!movie.media.isEmpty() && movie.media.get(0).hiddenInShow) + ", звук схований: " + (node != null && node.hiddenInShow));

        Map<Integer, double[]> frames = frames();
        PptxFx.Playback start = PptxFx.state(timeline, frames, 0, -1, 0);
        PptxFx.Playback half = PptxFx.state(timeline, frames, 0, 0, 0.25);
        PptxFx.Playback end = PptxFx.state(timeline, frames, 1, -1, 0);
        boolean hiddenAtStart = !start.shapes.get(4).visible;
        double opacityHalf = half.shapes.get(4).opacity;
        boolean shownAtEnd = end.shapes.get(4).visible && end.shapes.get(4).opacity > 0.99;
        check("Поява об'єкта йде плавно", hiddenAtStart && opacityHalf > 0.3 && opacityHalf < 0.7 && shownAtEnd,
            "до кроку сховано: " + hiddenAtStart + ", посередині прозорість " + String.format("%.2f", opacityHalf) + ", після кроку видно: " + shownAtEnd);

        PptxFx.Playback flyStart = PptxFx.state(timeline, frames, 1, 1, 0);
        PptxFx.Playback flyHalf = PptxFx.state(timeline, frames, 1, 1, 0.25);
        PptxFx.Playback flyEnd = PptxFx.state(timeline, frames, 2, -1, 0);
        double dx0 = flyStart.shapes.get(5).dx, dxHalf = flyHalf.shapes.get(5).dx, dxEnd = flyEnd.shapes.get(5).dx;
        check("Виліт зліва рухається до місця", dx0 < -0.3 && dxHalf > dx0 && dxHalf < -0.01 && Math.abs(dxEnd) < 0.001
            && Math.abs(dx0 + 0.738) < 0.01 && Math.abs(dxHalf + 0.369) < 0.01,
            String.format("зсув: початок %.3f, середина %.3f, кінець %.4f (чекали −0,738 → −0,369 → 0)", dx0, dxHalf, dxEnd));

        // Вирази, рух по кривій, прискорення, фільтри масок.
        double[] frame = {0.25, 0.5, 0.5, 0.2};
        check("Вирази p:anim", Math.abs(PptxFx.evaluate("#ppt_x", frame) - 0.5) < 1e-9 && Math.abs(PptxFx.evaluate("0-#ppt_w/2", frame) + 0.25) < 1e-9
            && Math.abs(PptxFx.evaluate("1+#ppt_w/2", frame) - 1.25) < 1e-9 && Math.abs(PptxFx.evaluate("#ppt_y-#ppt_h*0.5", frame) - 0.5) < 1e-9
            && Math.abs(PptxFx.evaluate("(#ppt_x+#ppt_w)*2", frame) - 2.0) < 1e-9,
            "#ppt_x=" + PptxFx.evaluate("#ppt_x", frame) + ", 0-#ppt_w/2=" + PptxFx.evaluate("0-#ppt_w/2", frame));
        double[][] path = PptxFx.motionPath("M 0 0 L 0.25 0.1 C 0.3 0.1 0.35 0.2 0.4 0.2 E");
        double[] mid = PptxFx.along(new double[][] {{0, 0}, {0.5, 0}}, 0.5);
        check("Траєкторія руху", path.length == 14 && Math.abs(path[13][0] - 0.4) < 1e-9 && Math.abs(mid[0] - 0.25) < 1e-9,
            "точок " + path.length + " (чекали 14), кінець " + path[path.length - 1][0] + ", середина шляху " + mid[0]);
        check("Прискорення", Math.abs(PptxFx.shaped(0.5, 0.5, 0.5) - 0.5) < 1e-9 && PptxFx.shaped(0.2, 0.5, 0.5) < 0.2
            && Math.abs(PptxFx.shaped(0.3, 0, 0) - 0.3) < 1e-9, "t=0,2 з розгоном " + PptxFx.shaped(0.2, 0.5, 0.5));
        PptxFx.Mask wipeLeft = PptxFx.maskFor("wipe(left)"), circleIn = PptxFx.maskFor("circle(in)"), none = PptxFx.maskFor("fade");
        check("Маски фільтрів animEffect", wipeLeft != null && wipeLeft.kind == PptxFx.Mask.WIPE && wipeLeft.side == PptxFx.LEFT
            && circleIn != null && !circleIn.outward && none == null && PptxFx.maskFor("wheel(8)").spokes == 8
            && PptxFx.maskFor("randombar(vertical)").vertical, "wipe(left), circle(in), wheel(8), fade → без маски");

        // Правила показу з файла (presProps.xml) і навігація зі схованими слайдами — як на Mac (29.11).
        String props = "<p:presentationPr " + NS + "><p:showPr loop=\"1\" showNarration=\"1\"><p:present/><p:sldAll/></p:showPr></p:presentationPr>";
        String manual = "<p:presentationPr " + NS + "><p:showPr useTimings=\"0\"/></p:presentationPr>";
        String kiosk = "<p:presentationPr " + NS + "><p:showPr loop=\"0\" useTimings=\"0\"><p:kiosk/></p:showPr></p:presentationPr>";
        PptxFx.Show loop = PptxFx.readShow(parse(props)), byHand = PptxFx.readShow(parse(manual)), booth = PptxFx.readShow(parse(kiosk)), absent = PptxFx.readShow(null);
        check("Правила показу: по колу, «вручну», кіоск, без файла", loop.loop && loop.useTimings && !byHand.loop && !byHand.useTimings
            && booth.kiosk && booth.loop && booth.useTimings && !absent.loop && absent.useTimings,
            "loop=1 → по колу " + loop.loop + "; useTimings=0 → час " + byHand.useTimings + "; кіоск → по колу " + booth.loop + ", час " + booth.useTimings
                + "; без файла → по колу " + absent.loop + ", час " + absent.useTimings);
        boolean[] hidden = {false, true, false, false};
        boolean[] lastHidden = {false, false, true};
        check("Навігація: схований слайд минаємо, після останнього — перший лише по колу",
            PptxFx.nextShown(hidden, 0, true) == 2 && PptxFx.nextShown(hidden, 3, true) == 0 && PptxFx.nextShown(hidden, 3, false) == -1
                && PptxFx.previousShown(hidden, 2) == 0 && PptxFx.previousShown(hidden, 0) == -1 && PptxFx.nextShown(lastHidden, 1, false) == -1
                && PptxFx.nextShown(lastHidden, 1, true) == 0 && PptxFx.nextShown(new boolean[] {false}, 0, true) == 0 && PptxFx.nextShown(new boolean[] {false}, 0, false) == -1
                && PptxFx.nextShown(hidden, -1, false) == 0,
            "[1, 2с, 3, 4]: після 1 → " + (PptxFx.nextShown(hidden, 0, true) + 1) + ", після 4 по колу → " + (PptxFx.nextShown(hidden, 3, true) + 1)
                + ", без кола → " + PptxFx.nextShown(hidden, 3, false) + ", перед 3 → " + (PptxFx.previousShown(hidden, 2) + 1));

        // Справжній файл: 3D animation example.pptx.
        String path3d = args.length > 0 ? args[0] : System.getProperty("user.home") + "/Downloads/3DPowerPoint-master/3D animation example.pptx";
        java.io.File real = new java.io.File(path3d);
        if (real.exists()) {
            System.out.println("Справжній файл: " + real.getName());
            try (ZipFile zip = new ZipFile(real)) {
                Element slide1 = parse(read(zip, "ppt/slides/slide1.xml")), slide2 = parse(read(zip, "ppt/slides/slide2.xml"));
                PptxFx.Transition t1 = PptxFx.readTransition(slide1), t2 = PptxFx.readTransition(slide2);
                check("Справжній перехід — morph 1,25 с, без клацання, автоперехід за 0 с",
                    t1.kind == PptxFx.Transition.MORPH && Math.abs(t1.duration - 1.25) < 1e-9 && !t1.advanceOnClick && t1.hasAdvance() && t1.advanceAfter == 0
                        && t2.kind == PptxFx.Transition.MORPH,
                    "слайд 1: kind " + t1.kind + ", " + t1.duration + " с, advClick " + t1.advanceOnClick + ", advTm " + t1.advanceAfter);
                PptxFx.Timeline real1 = PptxFx.readTimeline(slide1);
                PptxFx.MediaNode audio = real1.media.isEmpty() ? null : real1.media.get(0);
                check("Справжній звук: mp3 із початку, гучність 20 %, на 999 слайдів, значок схований",
                    audio != null && audio.slides == 999 && Math.abs(audio.volume - 0.2) < 1e-9 && audio.loops && audio.hiddenInShow
                        && real1.steps.size() == 1 && real1.steps.get(0).automatic
                        && real1.steps.get(0).behaviors.get(0).action.text.equals("playFrom(0.0)"),
                    audio == null ? "вузла немає" : "фігура " + audio.shapeId + ", numSld " + audio.slides + ", vol " + audio.volume + ", автокрок " + real1.steps.get(0).automatic);
            }
        } else {
            System.out.println("Справжнього файла немає (" + path3d + ") — цю частину пропущено");
        }
        System.out.println(failed == 0 ? "ПІДСУМОК: усе гаразд, " + passed + " перевірок" : "ПІДСУМОК: НЕ ПРОЙШЛО " + failed + " з " + (passed + failed));
        System.exit(failed == 0 ? 0 : 1);
    }

    static String read(ZipFile zip, String name) throws Exception {
        ZipEntry entry = zip.getEntry(name);
        try (InputStream in = zip.getInputStream(entry)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
