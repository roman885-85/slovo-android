package ua.church.slovo.android;

import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/// Те, що PowerPoint робить зі слайдом у часі: перехід між слайдами і анімація об'єктів усередині.
///
/// Перенесено зі «Слова» для Mac (Presentation/PPTXPlayback.swift). Формат — ECMA-376: `<p:transition>`
/// (як слайд змінює попередній) і `<p:timing>` (дерево часу: кроки за клацанням, у кожному — ефекти входу,
/// виходу, виділення й руху). Дерево читаємо рівно настільки, щоб порахувати для будь-якої миті стан кожної
/// фігури — видимість, прозорість, зсув, масштаб, поворот і маску «шторки». Саме малювання робить `Pptx`;
/// цей файл про картинки нічого не знає (і про Android теж: його можна перевірити на комп'ютері,
/// tools/PptxFxCheck.java).
///
/// Чого тут немає — чесно, як і на Mac: зміни кольору (`animClr`), кривих звуку, власних траєкторій по
/// клацанню на фігурі (`interactiveSeq`) і справжнього 3D (модель малюється своїм запасним знімком).
final class PptxFx {

    private PptxFx() { }

    // MARK: Правила показу з файла

    /// Як показувати слайди — «Показ слайдів → Настроїти показ» у PowerPoint (`ppt/presProps.xml`, `p:showPr`).
    /// Перенесено з Mac (`PPTXDocument.ShowSettings`).
    static final class Show {
        /// «Безперервний цикл до натискання Esc» (`loop="1"`) чи показ у кіоску: після останнього — знову перший.
        boolean loop;
        /// «Час показу слайдів»: `useTimings="0"` — «вручну», час слайдів не діє.
        boolean useTimings = true;
        /// Показ у кіоску (`p:kiosk`): слайди йдуть самі по колу.
        boolean kiosk;
    }

    /// `p:showPr` з кореня `presProps.xml`; `null` (файла немає) чи вузла немає — як за умовчанням у PowerPoint.
    static Show readShow(Element presProps) {
        Show result = new Show();
        Element settings = presProps == null ? null : Pptx.desc(presProps, "showPr");
        if (settings == null) return result;
        result.loop = "1".equals(Pptx.attr(settings, "loop"));
        result.useTimings = !"0".equals(Pptx.attr(settings, "useTimings"));
        result.kiosk = Pptx.child(settings, "kiosk") != null;
        // У кіоску PowerPoint сам іде по колу і за часом слайдів, хоч би що стояло в галочках.
        if (result.kiosk) {
            result.loop = true;
            result.useTimings = true;
        }
        return result;
    }

    /// Наступний слайд показу після `index`: схований (`show="0"`) минаємо, як PowerPoint; після останнього — перший,
    /// якщо `loop`. −1 — далі нічого. Як `PPTXDocument.nextShown(after:loop:)` на Mac.
    static int nextShown(boolean[] hidden, int index, boolean loop) {
        int count = hidden.length;
        int candidate = index + 1;
        for (int guard = 0; guard < count; guard++) {
            if (candidate >= count) {
                if (!loop) return -1;
                candidate = 0;
            }
            if (!hidden[candidate]) return candidate == index && !loop ? -1 : candidate;
            candidate++;
        }
        return -1;
    }

    /// Попередній показаний слайд перед `index` (схований минаємо); −1 — це перший.
    static int previousShown(boolean[] hidden, int index) {
        for (int candidate = Math.min(index, hidden.length) - 1; candidate >= 0; candidate--) {
            if (!hidden[candidate]) return candidate;
        }
        return -1;
    }

    // MARK: Сторона, напрямок, маска

    static final int LEFT = 0, RIGHT = 1, TOP = 2, BOTTOM = 3, LEFT_TOP = 4, RIGHT_TOP = 5, LEFT_BOTTOM = 6, RIGHT_BOTTOM = 7;

    /// Куди рухається вміст, коли перехід починається з цього боку (dx, dy).
    static double[] travel(int side) {
        switch (side) {
            case LEFT: return new double[] {1, 0};
            case RIGHT: return new double[] {-1, 0};
            case TOP: return new double[] {0, 1};
            case BOTTOM: return new double[] {0, -1};
            case LEFT_TOP: return new double[] {1, 1};
            case RIGHT_TOP: return new double[] {-1, 1};
            case LEFT_BOTTOM: return new double[] {1, -1};
            default: return new double[] {-1, -1};
        }
    }

    /// `l`, `u`, `r`, `d`, `lu`, `ru`, `ld`, `rd` — у файлі це напрямок РУХУ, а сторона початку — протилежна.
    static int fromMovement(String code, int fallback) {
        if (code == null) return fallback;
        switch (code) {
            case "l": return RIGHT;
            case "r": return LEFT;
            case "u": return BOTTOM;
            case "d": return TOP;
            case "lu": return RIGHT_BOTTOM;
            case "ru": return LEFT_BOTTOM;
            case "ld": return RIGHT_TOP;
            case "rd": return LEFT_TOP;
            default: return fallback;
        }
    }

    /// Назва боку у фільтрі ефекту: `wipe(left)`, `peek(up)`, `strips(downLeft)`; −1 — не відома.
    static int fromName(String name) {
        switch (name.toLowerCase(java.util.Locale.ROOT)) {
            case "left": return LEFT;
            case "right": return RIGHT;
            case "up": case "top": return TOP;
            case "down": case "bottom": return BOTTOM;
            case "leftup": case "lefttop": case "upleft": return LEFT_TOP;
            case "rightup": case "righttop": case "upright": return RIGHT_TOP;
            case "leftdown": case "leftbottom": case "downleft": return LEFT_BOTTOM;
            case "rightdown": case "rightbottom": case "downright": return RIGHT_BOTTOM;
            default: return -1;
        }
    }

    /// Маска відкриття: яка частина кадру вже видна, коли хід — `progress` (0…1). Малює `PptxMasks`.
    static final class Mask {
        static final int WIPE = 0, SPLIT = 1, BLINDS = 2, BOX = 3, CIRCLE = 4, DIAMOND = 5, PLUS = 6, WEDGE = 7, WHEEL = 8,
            CHECKER = 9, BARS = 10, DISSOLVE = 11;

        final int kind;
        /// З якого боку починається (шторка, смуги).
        int side = LEFT;
        /// Для `split`, `blinds`, `checker`, `bars`: смуги вертикальні чи горизонтальні.
        boolean vertical;
        /// `split`, `box`, `circle`, `diamond`, `plus`: росте від центру (true) чи стискається до нього (false).
        boolean outward = true;
        int spokes = 1;

        Mask(int kind) { this.kind = kind; }
    }

    // MARK: Перехід слайда

    static final class Transition {
        static final int CUT = 0, FADE = 1, PUSH = 2, COVER = 3, PULL = 4, ZOOM = 5, FLIP = 6, MORPH = 7, SPIN = 8,
            /// Відкриття маскою (шторка, шашки, коло тощо) — див. `mask`.
            MASK = 9;

        int kind = CUT;
        Mask mask;
        /// Для `push`, `cover`, `pull`, `flip`: звідки приходить новий слайд.
        int side = RIGHT;
        /// `fade` через чорне (`thruBlk`).
        boolean throughBlack;
        /// `zoom`: новий слайд наближається (true) чи віддаляється (false).
        boolean zoomIn = true;
        /// Для morph: `byObject`, `byWord`, `byChar`.
        String morphOption = "byObject";
        /// Тривалість у секундах.
        double duration = 0.7;
        /// Чи листає клацання (`advClick`, за умовчанням так).
        boolean advanceOnClick = true;
        /// Автоперехід через стільки секунд (`advTm`); від'ємне — немає.
        double advanceAfter = -1;

        boolean hasAdvance() { return advanceAfter >= 0; }

        boolean isInstant() { return kind == CUT || duration <= 0.01; }
    }

    /// Читає `<p:transition>` зі слайда — і з `mc:AlternateContent`, у якому PowerPoint ховає нові види.
    /// Спершу все, що лежить поза AlternateContent (старі файли), потім Choice, потім Fallback.
    static Transition readTransition(Element root) {
        List<Element> candidates = new ArrayList<>();
        for (Element child : Pptx.children(root, null)) {
            String local = Pptx.local(child);
            if (local.equals("transition")) candidates.add(child);
            if (local.equals("AlternateContent")) {
                for (Element option : Pptx.children(child, "Choice")) candidates.addAll(Pptx.children(option, "transition"));
                for (Element option : Pptx.children(child, "Fallback")) candidates.addAll(Pptx.children(option, "transition"));
            }
        }
        for (Element node : candidates) {
            Transition parsed = parseTransition(node);
            if (parsed != null) return parsed;
        }
        return new Transition();
    }

    /// Атрибут за локальним іменем, без огляду на префікс (`p14:dur`).
    static String attrLocal(Element element, String local) {
        if (element == null) return null;
        org.w3c.dom.NamedNodeMap all = element.getAttributes();
        for (int i = 0; i < all.getLength(); i++) {
            String name = all.item(i).getNodeName();
            int colon = name.lastIndexOf(':');
            if ((colon >= 0 ? name.substring(colon + 1) : name).equals(local)) return all.item(i).getNodeValue();
        }
        return null;
    }

    private static Double parseDouble(String text) {
        if (text == null) return null;
        try {
            return Double.valueOf(text.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Mask mask(int kind) { return new Mask(kind); }

    private static Transition parseTransition(Element node) {
        Transition result = new Transition();
        // Швидкість: `spd` або точна тривалість p14:dur у мілісекундах.
        String speed = Pptx.attr(node, "spd");
        result.duration = "fast".equals(speed) ? 0.5 : "slow".equals(speed) ? 1.0 : 0.75;
        Double ms = parseDouble(attrLocal(node, "dur"));
        if (ms != null) result.duration = ms / 1000;
        result.advanceOnClick = !"0".equals(Pptx.attr(node, "advClick"));
        Double after = parseDouble(Pptx.attr(node, "advTm"));
        if (after != null) result.advanceAfter = after / 1000;

        Element body = null;
        for (Element child : Pptx.children(node, null)) {
            String local = Pptx.local(child);
            if (!local.equals("sndAc") && !local.equals("extLst")) {
                body = child;
                break;
            }
        }
        // Порожній `<p:transition/>` — це «без ефекту», але з параметрами автоперегортання.
        if (body == null) return result;
        String name = Pptx.local(body);
        String dir = Pptx.attr(body, "dir");
        String orient = Pptx.attr(body, "orient");

        switch (name) {
            case "cut":
                result.kind = Transition.CUT;
                result.throughBlack = "1".equals(Pptx.attr(body, "thruBlk"));
                if (result.throughBlack) {
                    result.kind = Transition.FADE;
                    result.duration = Math.max(result.duration, 0.4);
                }
                break;
            case "fade":
                result.kind = Transition.FADE;
                result.throughBlack = "1".equals(Pptx.attr(body, "thruBlk"));
                break;
            case "push":
                result.kind = Transition.PUSH;
                result.side = fromMovement(dir, RIGHT);
                break;
            case "cover":
                result.kind = Transition.COVER;
                result.side = fromMovement(dir, RIGHT);
                break;
            case "pull":
                result.kind = Transition.PULL;
                result.side = fromMovement(dir, RIGHT);
                break;
            case "wipe": {
                Mask m = mask(Mask.WIPE);
                m.side = fromMovement(dir, RIGHT);
                result.kind = Transition.MASK;
                result.mask = m;
                break;
            }
            case "split": {
                Mask m = mask(Mask.SPLIT);
                m.vertical = "vert".equals(orient);
                m.outward = !"in".equals(dir);
                result.kind = Transition.MASK;
                result.mask = m;
                break;
            }
            case "blinds": {
                Mask m = mask(Mask.BLINDS);
                m.vertical = "vert".equals(dir);
                result.kind = Transition.MASK;
                result.mask = m;
                break;
            }
            case "checker": {
                Mask m = mask(Mask.CHECKER);
                m.vertical = "vert".equals(dir);
                result.kind = Transition.MASK;
                result.mask = m;
                break;
            }
            case "comb": {
                Mask m = mask(Mask.BLINDS);
                m.vertical = "vert".equals(dir);
                m.side = m.vertical ? TOP : LEFT;
                result.kind = Transition.MASK;
                result.mask = m;
                break;
            }
            case "randomBar": {
                Mask m = mask(Mask.BARS);
                m.vertical = "vert".equals(dir);
                result.kind = Transition.MASK;
                result.mask = m;
                break;
            }
            case "strips": {
                Mask m = mask(Mask.WIPE);
                m.side = fromMovement(dir, RIGHT_BOTTOM);
                result.kind = Transition.MASK;
                result.mask = m;
                break;
            }
            case "circle":
                result.kind = Transition.MASK;
                result.mask = mask(Mask.CIRCLE);
                break;
            case "diamond":
                result.kind = Transition.MASK;
                result.mask = mask(Mask.DIAMOND);
                break;
            case "plus":
                result.kind = Transition.MASK;
                result.mask = mask(Mask.PLUS);
                break;
            case "wedge":
                result.kind = Transition.MASK;
                result.mask = mask(Mask.WEDGE);
                break;
            case "wheel": {
                Mask m = mask(Mask.WHEEL);
                Double spokes = parseDouble(Pptx.attr(body, "spokes"));
                m.spokes = spokes == null ? 4 : spokes.intValue();
                result.kind = Transition.MASK;
                result.mask = m;
                break;
            }
            case "dissolve": case "glitter": case "honeycomb": case "shred": case "flash": case "newsflash":
                result.kind = name.equals("newsflash") ? Transition.SPIN : Transition.MASK;
                if (!name.equals("newsflash")) result.mask = mask(Mask.DISSOLVE);
                break;
            case "zoom":
                result.kind = Transition.ZOOM;
                result.zoomIn = !"out".equals(dir);
                break;
            case "vortex": case "warp": case "flythrough":
                result.kind = Transition.ZOOM;
                result.zoomIn = !"out".equals(dir) && !name.equals("warp");
                break;
            case "flip":
                result.kind = Transition.FLIP;
                result.side = fromMovement(dir, RIGHT);
                break;
            case "switch": case "gallery": case "conveyor": case "pan": case "ferris":
                result.kind = Transition.PUSH;
                result.side = fromMovement(dir, RIGHT);
                break;
            case "doors": case "window": case "prism": case "ripple": {
                Mask m = mask(name.equals("ripple") ? Mask.CIRCLE : Mask.SPLIT);
                m.vertical = !"horz".equals(dir == null ? "vert" : dir);
                m.outward = !name.equals("window");
                result.kind = Transition.MASK;
                result.mask = m;
                break;
            }
            case "reveal": case "wheelReverse": case "random":
                result.kind = Transition.FADE;
                break;
            case "morph":
                result.kind = Transition.MORPH;
                String option = Pptx.attr(body, "option");
                result.morphOption = option == null ? "byObject" : option;
                break;
            default:
                return null;
        }
        return result;
    }

    // MARK: Стани фігури

    /// Стан абзацу: ефекти «по абзацах» чіпають лише їх.
    static final class ParaState {
        boolean visible = true;
        double opacity = 1;
    }

    /// Стан однієї фігури в мить анімації. Усе — у частках полотна (зсув) чи множниками.
    static final class ShapeState {
        boolean visible = true;
        double opacity = 1;
        /// Зсув центра, частки ширини й висоти слайда.
        double dx, dy;
        double scaleX = 1, scaleY = 1;
        /// Поворот додатково до власного, градуси за годинниковою стрілкою.
        double rotation;
        /// Маска відкриття (ефект «шторка», «коло»): фігура показана лише всередині неї (`revealLeaving` — поза нею).
        Mask reveal;
        double revealProgress;
        boolean revealLeaving;
        Map<Integer, ParaState> paragraphs = new HashMap<>();

        boolean isIdentity() {
            return visible && opacity >= 0.9999 && dx == 0 && dy == 0 && scaleX == 1 && scaleY == 1 && rotation == 0
                && reveal == null && paragraphs.isEmpty();
        }
    }

    /// Усі стани слайда в мить: за номером фігури (`cNvPr id`).
    static final class Playback {
        final Map<Integer, ShapeState> shapes = new HashMap<>();
    }

    /// Стан фігури з урахуванням груп, у яких вона стоїть.
    static ShapeState combined(Playback state, int id, List<Integer> ancestry) {
        ShapeState own = state.shapes.get(id);
        ShapeState result = new ShapeState();
        if (own != null) {
            result.visible = own.visible;
            result.opacity = own.opacity;
            result.dx = own.dx;
            result.dy = own.dy;
            result.scaleX = own.scaleX;
            result.scaleY = own.scaleY;
            result.rotation = own.rotation;
            result.reveal = own.reveal;
            result.revealProgress = own.revealProgress;
            result.revealLeaving = own.revealLeaving;
            result.paragraphs = own.paragraphs;
        }
        for (int group : ancestry) {
            ShapeState outer = state.shapes.get(group);
            if (outer == null) continue;
            result.visible = result.visible && outer.visible;
            result.opacity *= outer.opacity;
            result.dx += outer.dx;
            result.dy += outer.dy;
            result.scaleX *= outer.scaleX;
            result.scaleY *= outer.scaleY;
            result.rotation += outer.rotation;
            if (result.reveal == null) {
                result.reveal = outer.reveal;
                result.revealProgress = outer.revealProgress;
                result.revealLeaving = outer.revealLeaving;
            }
        }
        return result;
    }

    // MARK: Дерево часу

    static final class Action {
        static final int VISIBILITY = 0, OPACITY = 1, EFFECT = 2, PROPERTY = 3, SCALE = 4, ROTATE = 5, MOTION = 6, MEDIA = 7;

        final int type;
        /// VISIBILITY: стати видимою; EFFECT: поява (true) чи зникнення.
        boolean flag;
        /// OPACITY: значення.
        double number;
        /// EFFECT: маска (`null` — проста прозорість).
        Mask mask;
        /// PROPERTY: назва властивості; MEDIA: команда.
        String text = "";
        /// PROPERTY: ключі (час 0…1, вираз).
        double[] keyTimes = new double[0];
        String[] keyExprs = new String[0];
        /// SCALE: від (x, y), до (x, y).
        double[] scale = {1, 1, 1, 1};
        /// ROTATE: від, до (градуси).
        double rotFrom, rotTo;
        /// MOTION: ламана в частках слайда відносно початкового місця.
        double[][] points = new double[0][];

        Action(int type) { this.type = type; }
    }

    static final class Behavior {
        int shapeId;
        /// Діапазон абзаців (`pRg`); −1 — вся фігура.
        int paraFrom = -1, paraTo = -1;
        /// Секунди від клацання, що запускає крок.
        double begin;
        double duration;
        /// `fill="hold"`: після кінця лишається в кінцевому стані.
        boolean hold;
        double accel, decel;
        boolean autoReverse;
        double repeatCount = 1;
        Action action;
    }

    static final class Step {
        /// Крок стартує сам, щойно слайд на екрані (без клацання).
        boolean automatic;
        final List<Behavior> behaviors = new ArrayList<>();

        /// Коли закінчується останній ефект кроку.
        double duration() {
            double most = 0;
            for (Behavior b : behaviors) most = Math.max(most, b.begin + b.duration * b.repeatCount);
            return most;
        }
    }

    /// Звук і відео слайда з `<p:audio>`/`<p:video>`.
    static final class MediaNode {
        int shapeId;
        double volume = 1;
        boolean muted;
        /// Скільки слайдів грає без зупинки (`numSld`); 1 — лише цей.
        int slides = 1;
        boolean loops;
        /// Показувати значок, коли не грає (`showWhenStopped`).
        boolean showWhenStopped = true;
        /// Сховати під час показу (`display="0"` на `cTn`).
        boolean hiddenInShow;
    }

    static final class Timeline {
        final List<Step> steps = new ArrayList<>();
        final List<MediaNode> media = new ArrayList<>();
        /// Фігури, що з'являються лише ефектом входу: до нього їх не видно.
        final Set<Integer> initiallyHidden = new HashSet<>();

        boolean isEmpty() { return steps.isEmpty(); }

        Set<Integer> hiddenMedia() {
            Set<Integer> ids = new HashSet<>();
            for (MediaNode m : media) if (m.hiddenInShow) ids.add(m.shapeId);
            return ids;
        }

        MediaNode mediaOf(int shapeId) {
            for (MediaNode m : media) if (m.shapeId == shapeId) return m;
            return null;
        }
    }

    static Timeline readTimeline(Element root) {
        Timeline result = new Timeline();
        Element timing = null;
        for (Element child : Pptx.children(root, null)) {
            if (Pptx.local(child).equals("timing")) {
                timing = child;
                break;
            }
        }
        Element tree = timing == null ? null : Pptx.child(timing, "tnLst");
        if (tree == null) return result;

        // Корінь: p:par → cTn → childTnLst → p:seq (mainSeq) і, окремо, p:audio / p:video.
        for (Element node : Pptx.descs(tree, "seq")) {
            Element cTn = Pptx.child(node, "cTn");
            if (cTn == null || !"mainSeq".equals(Pptx.attr(cTn, "nodeType"))) continue;
            Element list = Pptx.child(cTn, "childTnLst");
            for (Element clickPar : Pptx.children(list, "par")) {
                Element clickTn = Pptx.child(clickPar, "cTn");
                if (clickTn == null) continue;
                Step step = new Step();
                // `delay="indefinite"` чекає клацання, а умова `onBegin` від самого mainSeq — старт без нього.
                for (Element cond : Pptx.children(Pptx.child(clickTn, "stCondLst"), null)) {
                    if ("onBegin".equals(Pptx.attr(cond, "evt"))) step.automatic = true;
                }
                walk(clickTn, 0, true, step.behaviors);
                if (!step.behaviors.isEmpty()) result.steps.add(step);
            }
        }

        // Початкова видимість: якщо перша дія з видимістю — «стати видимою», фігури до кроку не видно.
        Set<Integer> seen = new HashSet<>();
        for (Step step : result.steps) {
            List<Behavior> sorted = new ArrayList<>(step.behaviors);
            Collections.sort(sorted, (a, b) -> Double.compare(a.begin, b.begin));
            for (Behavior behavior : sorted) {
                if (behavior.action.type != Action.VISIBILITY) continue;
                if (seen.add(behavior.shapeId)) {
                    if (behavior.action.flag && behavior.paraFrom < 0) result.initiallyHidden.add(behavior.shapeId);
                }
            }
        }

        // Звук і відео.
        for (String kind : new String[] {"audio", "video"}) {
            for (Element node : Pptx.descs(tree, kind)) {
                Element cMedia = Pptx.child(node, "cMediaNode");
                Element target = cMedia == null ? null : Pptx.path(cMedia, "tgtEl", "spTgt");
                Double id = target == null ? null : parseDouble(Pptx.attr(target, "spid"));
                if (id == null) continue;
                MediaNode info = new MediaNode();
                info.shapeId = id.intValue();
                Double volume = parseDouble(Pptx.attr(cMedia, "vol"));
                info.volume = (volume == null ? 100_000 : volume) / 100_000;
                info.muted = "1".equals(Pptx.attr(cMedia, "mute"));
                Double slides = parseDouble(Pptx.attr(cMedia, "numSld"));
                info.slides = slides == null ? 1 : slides.intValue();
                info.showWhenStopped = !"0".equals(Pptx.attr(cMedia, "showWhenStopped"));
                Element cTn = Pptx.child(cMedia, "cTn");
                if (cTn != null) {
                    info.loops = "indefinite".equals(Pptx.attr(cTn, "repeatCount"));
                    // «Сховати під час показу» — лише у значка звуку; ролик мусить бути видно.
                    info.hiddenInShow = kind.equals("audio") && "0".equals(Pptx.attr(cTn, "display"));
                }
                result.media.add(info);
            }
        }
        return result;
    }

    /// Обхід вузлів часу: накопичує затримку й збирає поведінки.
    private static void walk(Element cTn, double offset, boolean isClickRoot, List<Behavior> behaviors) {
        double base = offset;
        if (!isClickRoot) base += delay(cTn);
        for (Element child : Pptx.children(Pptx.child(cTn, "childTnLst"), null)) {
            switch (Pptx.local(child)) {
                case "par": case "seq": case "excl": {
                    Element inner = Pptx.child(child, "cTn");
                    if (inner != null) walk(inner, base, false, behaviors);
                    break;
                }
                case "set": case "anim": case "animEffect": case "animScale": case "animRot": case "animMotion": case "cmd": {
                    Behavior behavior = behavior(child, base);
                    if (behavior != null) behaviors.add(behavior);
                    break;
                }
                default:
                    break;
            }
        }
    }

    /// Затримка вузла в секундах з `stCondLst/cond@delay`; «indefinite» — 0 (його запускає клацання).
    private static double delay(Element cTn) {
        for (Element cond : Pptx.children(Pptx.child(cTn, "stCondLst"), null)) {
            Double ms = parseDouble(Pptx.attr(cond, "delay"));
            if (ms != null) return ms / 1000;
        }
        return 0;
    }

    private static String firstText(Element holder) {
        return holder == null ? "" : holder.getTextContent().trim();
    }

    private static Behavior behavior(Element node, double offset) {
        Element common = Pptx.child(node, "cBhvr");
        Element cTn = common == null ? null : Pptx.child(common, "cTn");
        Element spTgt = common == null ? null : Pptx.path(common, "tgtEl", "spTgt");
        Double id = spTgt == null ? null : parseDouble(Pptx.attr(spTgt, "spid"));
        if (cTn == null || id == null) return null;
        Behavior behavior = new Behavior();
        behavior.shapeId = id.intValue();
        Element range = Pptx.path(spTgt, "txEl", "pRg");
        Double start = range == null ? null : parseDouble(Pptx.attr(range, "st"));
        Double end = range == null ? null : parseDouble(Pptx.attr(range, "end"));
        if (start != null && end != null) {
            behavior.paraFrom = start.intValue();
            behavior.paraTo = Math.max(start.intValue(), end.intValue());
        }
        Double durationMs = parseDouble(Pptx.attr(cTn, "dur"));
        behavior.duration = Math.max(0, (durationMs == null ? 0 : durationMs) / 1000);
        behavior.begin = offset + delay(cTn);
        behavior.hold = "hold".equals(Pptx.attr(cTn, "fill"));
        Double accel = parseDouble(Pptx.attr(cTn, "accel")), decel = parseDouble(Pptx.attr(cTn, "decel"));
        behavior.accel = (accel == null ? 0 : accel) / 100_000;
        behavior.decel = (decel == null ? 0 : decel) / 100_000;
        behavior.autoReverse = "1".equals(Pptx.attr(cTn, "autoRev"));
        String repeat = Pptx.attr(cTn, "repeatCount");
        if (repeat != null) {
            if (repeat.equals("indefinite")) {
                behavior.repeatCount = 1;
            } else {
                Double count = parseDouble(repeat);
                behavior.repeatCount = (count == null ? 1000 : count) / 1000;
            }
        }
        String attribute = firstText(Pptx.path(common, "attrNameLst", "attrName"));

        switch (Pptx.local(node)) {
            case "set": {
                Element to = Pptx.child(node, "to");
                Element str = to == null ? null : Pptx.child(to, "strVal"), flt = to == null ? null : Pptx.child(to, "fltVal");
                String value = str != null && Pptx.attr(str, "val") != null ? Pptx.attr(str, "val") : flt != null && Pptx.attr(flt, "val") != null ? Pptx.attr(flt, "val") : "";
                if (attribute.equals("style.visibility")) {
                    behavior.action = new Action(Action.VISIBILITY);
                    behavior.action.flag = value.equals("visible");
                } else if (attribute.equals("style.opacity")) {
                    Double opacity = parseDouble(value);
                    behavior.action = new Action(Action.OPACITY);
                    behavior.action.number = opacity == null ? 1 : opacity;
                } else {
                    return null;
                }
                break;
            }
            case "animEffect": {
                String filter = Pptx.attr(node, "filter");
                behavior.action = new Action(Action.EFFECT);
                behavior.action.flag = !"out".equals(Pptx.attr(node, "transition"));
                behavior.action.mask = maskFor(filter == null ? "fade" : filter);
                break;
            }
            case "anim": {
                List<Double> times = new ArrayList<>();
                List<String> exprs = new ArrayList<>();
                for (Element tav : Pptx.children(Pptx.child(node, "tavLst"), null)) {
                    Double time = parseDouble(Pptx.attr(tav, "tm"));
                    Element value = Pptx.child(tav, "val");
                    String text = "0";
                    if (value != null) {
                        for (String kind : new String[] {"strVal", "fltVal", "intVal"}) {
                            Element holder = Pptx.child(value, kind);
                            if (holder != null && Pptx.attr(holder, "val") != null) {
                                text = Pptx.attr(holder, "val");
                                break;
                            }
                        }
                    }
                    times.add((time == null ? 0 : time) / 100_000);
                    exprs.add(text);
                }
                if (times.isEmpty() && Pptx.attr(node, "to") != null) {
                    times.add(0.0);
                    exprs.add(Pptx.attr(node, "from") != null ? Pptx.attr(node, "from") : "#" + attribute);
                    times.add(1.0);
                    exprs.add(Pptx.attr(node, "to"));
                }
                if (times.isEmpty()) return null;
                behavior.action = new Action(Action.PROPERTY);
                behavior.action.text = attribute;
                behavior.action.keyTimes = new double[times.size()];
                for (int i = 0; i < times.size(); i++) behavior.action.keyTimes[i] = times.get(i);
                behavior.action.keyExprs = exprs.toArray(new String[0]);
                break;
            }
            case "animScale": {
                double[] from = factor(Pptx.child(node, "from")), to = factor(Pptx.child(node, "to")), by = factor(Pptx.child(node, "by"));
                behavior.action = new Action(Action.SCALE);
                if (to != null) behavior.action.scale = new double[] {from == null ? 1 : from[0], from == null ? 1 : from[1], to[0], to[1]};
                else if (by != null) behavior.action.scale = new double[] {1, 1, by[0], by[1]};
                else return null;
                break;
            }
            case "animRot": {
                Double by = parseDouble(Pptx.attr(node, "by")), from = parseDouble(Pptx.attr(node, "from")), to = parseDouble(Pptx.attr(node, "to"));
                behavior.action = new Action(Action.ROTATE);
                if (to != null) {
                    behavior.action.rotFrom = from == null ? 0 : from / 60_000;
                    behavior.action.rotTo = to / 60_000;
                } else if (by != null) {
                    behavior.action.rotFrom = 0;
                    behavior.action.rotTo = by / 60_000;
                } else {
                    return null;
                }
                break;
            }
            case "animMotion": {
                String path = Pptx.attr(node, "path");
                if (path == null) return null;
                double[][] points = motionPath(path);
                if (points.length < 2) return null;
                behavior.action = new Action(Action.MOTION);
                behavior.action.points = points;
                break;
            }
            case "cmd": {
                behavior.action = new Action(Action.MEDIA);
                String cmd = Pptx.attr(node, "cmd");
                behavior.action.text = cmd == null ? "" : cmd;
                break;
            }
            default:
                return null;
        }
        return behavior;
    }

    private static double[] factor(Element element) {
        if (element == null) return null;
        Double x = parseDouble(Pptx.attr(element, "x")), y = parseDouble(Pptx.attr(element, "y"));
        return new double[] {(x == null ? 100_000 : x) / 100_000, (y == null ? 100_000 : y) / 100_000};
    }

    /// Фільтр `animEffect` → маска. `null` — просто плавна поява.
    static Mask maskFor(String filter) {
        int open = filter.indexOf('(');
        String name = (open >= 0 ? filter.substring(0, open) : filter).toLowerCase(java.util.Locale.ROOT);
        List<String> arguments = new ArrayList<>();
        if (open >= 0) {
            String inner = filter.substring(open + 1);
            if (inner.endsWith(")")) inner = inner.substring(0, inner.length() - 1);
            for (String part : inner.split(",")) {
                String trimmed = part.trim().toLowerCase(java.util.Locale.ROOT);
                if (!trimmed.isEmpty()) arguments.add(trimmed);
            }
        }
        String first = arguments.isEmpty() ? "" : arguments.get(0);
        switch (name) {
            case "wipe": case "peek": {
                Mask m = new Mask(Mask.WIPE);
                int side = fromName(first);
                m.side = side < 0 ? LEFT : side;
                return m;
            }
            case "strips": {
                Mask m = new Mask(Mask.WIPE);
                int side = fromName(first);
                m.side = side < 0 ? LEFT_TOP : side;
                return m;
            }
            case "split": {
                Mask m = new Mask(Mask.SPLIT);
                m.vertical = arguments.contains("vertical");
                m.outward = !arguments.contains("in");
                return m;
            }
            case "barn": {
                Mask m = new Mask(Mask.SPLIT);
                m.vertical = first.contains("vertical");
                m.outward = first.startsWith("out");
                return m;
            }
            case "blinds": {
                Mask m = new Mask(Mask.BLINDS);
                m.vertical = first.equals("vertical");
                return m;
            }
            case "box": { Mask m = new Mask(Mask.BOX); m.outward = !first.equals("in"); return m; }
            case "circle": { Mask m = new Mask(Mask.CIRCLE); m.outward = !first.equals("in"); return m; }
            case "diamond": { Mask m = new Mask(Mask.DIAMOND); m.outward = !first.equals("in"); return m; }
            case "plus": { Mask m = new Mask(Mask.PLUS); m.outward = !first.equals("in"); return m; }
            case "wedge": return new Mask(Mask.WEDGE);
            case "wheel": {
                Mask m = new Mask(Mask.WHEEL);
                Double spokes = parseDouble(first);
                m.spokes = spokes == null ? 4 : spokes.intValue();
                return m;
            }
            case "checkerboard": { Mask m = new Mask(Mask.CHECKER); m.vertical = first.equals("down"); return m; }
            case "randombar": { Mask m = new Mask(Mask.BARS); m.vertical = first.equals("vertical"); return m; }
            case "dissolve": case "pixelate": case "image": return new Mask(Mask.DISSOLVE);
            default: return null;
        }
    }

    /// Траєкторія `M x y L x y C … E` — частки слайда. Криву Безьє розкладаємо на відрізки.
    static double[][] motionPath(String path) {
        List<double[]> points = new ArrayList<>();
        String command = "M";
        List<Double> numbers = new ArrayList<>();
        for (String token : path.split("[ ,]+")) {
            if (token.isEmpty()) continue;
            Double value = parseDouble(token);
            if (value != null) {
                numbers.add(value);
            } else if (token.length() == 1 && Character.isLetter(token.charAt(0))) {
                flush(command, numbers, points);
                command = token;
            }
        }
        flush(command, numbers, points);
        return points.toArray(new double[0][]);
    }

    private static void flush(String command, List<Double> numbers, List<double[]> points) {
        if (numbers.isEmpty()) return;
        switch (command) {
            case "M": case "L": case "m": case "l":
                for (int i = 0; i + 1 < numbers.size(); i += 2) points.add(new double[] {numbers.get(i), numbers.get(i + 1)});
                break;
            case "C": case "c":
                for (int i = 0; i + 5 < numbers.size(); i += 6) {
                    double[] start = points.isEmpty() ? new double[] {0, 0} : points.get(points.size() - 1);
                    double c1x = numbers.get(i), c1y = numbers.get(i + 1), c2x = numbers.get(i + 2), c2y = numbers.get(i + 3);
                    double ex = numbers.get(i + 4), ey = numbers.get(i + 5);
                    for (int step = 1; step <= 12; step++) {
                        double t = step / 12.0, u = 1 - t;
                        points.add(new double[] {
                            u * u * u * start[0] + 3 * u * u * t * c1x + 3 * u * t * t * c2x + t * t * t * ex,
                            u * u * u * start[1] + 3 * u * u * t * c1y + 3 * u * t * t * c2y + t * t * t * ey});
                    }
                }
                break;
            default:
                break;
        }
        numbers.clear();
    }

    // MARK: Рахунок стану

    /// Стан слайда, коли виконано `completed` кроків і (необов'язково, `activeStep` ≥ 0) триває наступний на
    /// `activeTime` секунді. `frames` — місце фігур за `cNvPr id`: {x, y, ширина, висота} у частках слайда
    /// (у груп — об'єднання дітей); потрібне, щоб порахувати вирази `#ppt_x`.
    static Playback state(Timeline timeline, Map<Integer, double[]> frames, int completed, int activeStep, double activeTime) {
        Playback result = new Playback();
        for (int id : timeline.initiallyHidden) {
            ShapeState hidden = new ShapeState();
            hidden.visible = false;
            result.shapes.put(id, hidden);
        }
        for (int index = 0; index < Math.min(completed, timeline.steps.size()); index++) {
            for (Behavior behavior : timeline.steps.get(index).behaviors) apply(behavior, Double.POSITIVE_INFINITY, frames, result);
        }
        if (activeStep >= 0 && activeStep < timeline.steps.size()) {
            for (Behavior behavior : timeline.steps.get(activeStep).behaviors) apply(behavior, activeTime, frames, result);
        }
        return result;
    }

    private static void apply(Behavior behavior, double time, Map<Integer, double[]> frames, Playback result) {
        double local = time - behavior.begin;
        if (local < 0) return;
        int id = behavior.shapeId;

        double progress = 1;
        boolean ended;
        if (behavior.duration > 0) {
            double total = behavior.duration * behavior.repeatCount * (behavior.autoReverse ? 2 : 1);
            ended = local >= total;
            if (!ended) {
                double span = behavior.duration * (behavior.autoReverse ? 2 : 1);
                double cycle = local % span;
                progress = cycle / behavior.duration;
                if (behavior.autoReverse && progress > 1) progress = 2 - progress;
                progress = shaped(progress, behavior.accel, behavior.decel);
            } else {
                progress = behavior.autoReverse ? 0 : 1;
            }
        } else {
            ended = true;
        }
        // Дія без `fill="hold"` після кінця знімається (виділення: пульс, поворот).
        if (ended && !behavior.hold) {
            int type = behavior.action.type;
            if (type != Action.VISIBILITY && type != Action.OPACITY) return;
        }

        ShapeState state = result.shapes.get(id);
        if (state == null) {
            state = new ShapeState();
            result.shapes.put(id, state);
        }
        double[] frame = frames.get(id);
        if (frame == null) frame = new double[] {0, 0, 1, 1};
        double centerX = frame[0] + frame[2] / 2, centerY = frame[1] + frame[3] / 2;
        Action action = behavior.action;

        switch (action.type) {
            case Action.VISIBILITY:
                if (behavior.paraFrom >= 0) {
                    for (int paragraph = behavior.paraFrom; paragraph <= behavior.paraTo; paragraph++) paragraphOf(state, paragraph).visible = action.flag;
                } else {
                    state.visible = action.flag;
                }
                break;
            case Action.OPACITY:
                state.opacity = action.number;
                break;
            case Action.EFFECT: {
                boolean entering = action.flag;
                if (behavior.paraFrom >= 0 && action.mask == null) {
                    for (int paragraph = behavior.paraFrom; paragraph <= behavior.paraTo; paragraph++) {
                        paragraphOf(state, paragraph).opacity = entering ? progress : 1 - progress;
                    }
                } else if (action.mask != null) {
                    boolean finished = ended && behavior.duration > 0;
                    if (entering) {
                        if (finished) {
                            state.reveal = null;
                        } else {
                            state.reveal = action.mask;
                            state.revealProgress = progress;
                            state.revealLeaving = false;
                        }
                    } else {
                        state.reveal = action.mask;
                        state.revealProgress = progress;
                        state.revealLeaving = true;
                        if (finished) state.visible = false;
                    }
                } else {
                    state.opacity *= entering ? progress : 1 - progress;
                }
                break;
            }
            case Action.PROPERTY: {
                double value = interpolate(action.keyTimes, action.keyExprs, progress, frame);
                switch (action.text) {
                    case "ppt_x": state.dx = value - centerX; break;
                    case "ppt_y": state.dy = value - centerY; break;
                    case "ppt_w": state.scaleX = frame[2] > 0 ? Math.max(0, value) / frame[2] : 1; break;
                    case "ppt_h": state.scaleY = frame[3] > 0 ? Math.max(0, value) / frame[3] : 1; break;
                    case "style.rotation": case "r": state.rotation = value; break;
                    case "style.opacity": state.opacity = Math.max(0, Math.min(1, value)); break;
                    default: break;
                }
                break;
            }
            case Action.SCALE:
                state.scaleX *= action.scale[0] + (action.scale[2] - action.scale[0]) * progress;
                state.scaleY *= action.scale[1] + (action.scale[3] - action.scale[1]) * progress;
                break;
            case Action.ROTATE:
                state.rotation += action.rotFrom + (action.rotTo - action.rotFrom) * progress;
                break;
            case Action.MOTION: {
                double[] point = along(action.points, progress);
                state.dx += point[0];
                state.dy += point[1];
                break;
            }
            default:
                break;
        }
    }

    private static ParaState paragraphOf(ShapeState state, int index) {
        ParaState item = state.paragraphs.get(index);
        if (item == null) {
            item = new ParaState();
            state.paragraphs.put(index, item);
        }
        return item;
    }

    /// Прискорення і сповільнення: частки часу, що розганяється і гальмується.
    static double shaped(double t, double accel, double decel) {
        double a = Math.max(0, Math.min(1, accel)), d = Math.max(0, Math.min(1, decel));
        if (!(a > 0 || d > 0)) return t;
        double top = 1 / (1 - a / 2 - d / 2);
        if (t < a) return top * t * t / (2 * a);
        if (t <= 1 - d) return top * (t - a / 2);
        double rest = 1 - t;
        return 1 - top * rest * rest / (2 * d);
    }

    private static double interpolate(double[] times, String[] exprs, double progress, double[] frame) {
        int n = times.length;
        if (n == 0) return 0;
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> Double.compare(times[a], times[b]));
        if (progress <= times[order[0]]) return evaluate(exprs[order[0]], frame);
        for (int i = 1; i < n; i++) {
            int a = order[i - 1], b = order[i];
            if (progress <= times[b]) {
                double span = times[b] - times[a];
                double fraction = span > 0 ? (progress - times[a]) / span : 1;
                double va = evaluate(exprs[a], frame), vb = evaluate(exprs[b], frame);
                return va + (vb - va) * fraction;
            }
        }
        return evaluate(exprs[order[n - 1]], frame);
    }

    static double[] along(double[][] points, double progress) {
        double[] lengths = new double[points.length - 1];
        double total = 0;
        for (int i = 1; i < points.length; i++) {
            lengths[i - 1] = Math.hypot(points[i][0] - points[i - 1][0], points[i][1] - points[i - 1][1]);
            total += lengths[i - 1];
        }
        if (!(total > 0)) return points[points.length - 1];
        double distance = total * Math.max(0, Math.min(1, progress));
        for (int i = 0; i < lengths.length; i++) {
            if (distance <= lengths[i] || i == lengths.length - 1) {
                double f = lengths[i] > 0 ? Math.min(1, distance / lengths[i]) : 1;
                double[] a = points[i], b = points[i + 1];
                return new double[] {a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f};
            }
            distance -= lengths[i];
        }
        return points[points.length - 1];
    }

    // MARK: Вирази зі значень p:anim

    /// `#ppt_x`, `0-#ppt_w/2`, `1+#ppt_w/2`, `#ppt_y-#ppt_h*0.5`: ppt_x і ppt_y — ЦЕНТР фігури в частках слайда.
    static double evaluate(String text, double[] frame) {
        Parser parser = new Parser(text.replace(" ", ""), frame);
        return parser.sum();
    }

    private static final class Parser {
        private final String s;
        private final double[] frame;
        private int position;

        Parser(String s, double[] frame) {
            this.s = s;
            this.frame = frame;
        }

        double sum() {
            double value = product();
            while (position < s.length() && (s.charAt(position) == '+' || s.charAt(position) == '-')) {
                char op = s.charAt(position++);
                double right = product();
                value = op == '+' ? value + right : value - right;
            }
            return value;
        }

        double product() {
            double value = atom();
            while (position < s.length() && (s.charAt(position) == '*' || s.charAt(position) == '/')) {
                char op = s.charAt(position++);
                double right = atom();
                if (op == '*') value *= right;
                else value = right == 0 ? 0 : value / right;
            }
            return value;
        }

        double atom() {
            if (position >= s.length()) return 0;
            char c = s.charAt(position);
            if (c == '(') {
                position++;
                double value = sum();
                if (position < s.length() && s.charAt(position) == ')') position++;
                return value;
            }
            if (c == '-') {
                position++;
                return -atom();
            }
            if (c == '#') {
                position++;
                StringBuilder name = new StringBuilder();
                while (position < s.length() && (Character.isLetter(s.charAt(position)) || s.charAt(position) == '_')) name.append(s.charAt(position++));
                switch (name.toString()) {
                    case "ppt_x": return frame[0] + frame[2] / 2;
                    case "ppt_y": return frame[1] + frame[3] / 2;
                    case "ppt_w": return frame[2];
                    case "ppt_h": return frame[3];
                    default: return 0;
                }
            }
            StringBuilder number = new StringBuilder();
            while (position < s.length() && (Character.isDigit(s.charAt(position)) || s.charAt(position) == '.' || s.charAt(position) == 'e')) {
                number.append(s.charAt(position++));
            }
            if (number.length() == 0) {
                position++;
                return 0;
            }
            Double value = parseDouble(number.toString());
            return value == null ? 0 : value;
        }
    }
}
