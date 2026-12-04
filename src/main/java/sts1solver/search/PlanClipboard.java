package sts1solver.search;

import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import sts1solver.ui.RouteRow;
import sts1solver.util.Log;

/**
 * P9 (user m00853): the plan on the clipboard, as plain text.
 *
 * <p>The text is assembled by {@link sts1solver.Gameplay} from the SAME rows the panel draws
 * ({@code Gameplay.route()}), so a copied plan can never disagree with the screen. The user chose the
 * plain-text format over JSON: it is meant to be pasted into a chat or a bug report as is.
 *
 * <p>Headless environments (the gate suite) have no clipboard. That is not an error the player
 * should lose the text to: it is written next to solver.log instead, and the returned message carries
 * the path so the panel can say where it went.
 */
public final class PlanClipboard {

    /** Hard cap on the copied text; the tail is cut, never the head (the header matters most). */
    public static final int LIMIT = 12000;

    private PlanClipboard() {
    }

    /**
     * Put {@code text} on the system clipboard (or the fallback file) and describe what happened.
     *
     * @return a one-line status for the panel, never null
     */
    public static String put(String text) {
        String body = text == null ? "" : text;
        if (body.length() > LIMIT) {
            body = body.substring(0, LIMIT) + "\n…（已截断）";
        }
        try {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(body), null);
            return "已复制计划（" + body.length() + " 字符）";
        } catch (Throwable t) {
            File f = new File(Log.dir(), "clipboard-"
                    + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".txt");
            try {
                Files.write(f.toPath(), body.getBytes(StandardCharsets.UTF_8));
                return "剪贴板不可用（" + t.getClass().getSimpleName() + "），计划已写入 "
                        + f.getAbsolutePath();
            } catch (Throwable e) {
                Log.warn("copy plan failed (m00853): " + e);
                return "复制失败：" + e;
            }
        }
    }

    /**
     * The plan's turn rows as plain lines: one line per turn, one indented line per action.
     *
     * <p>{@code currentStep} marks the next step with 「▶」 so a pasted plan still says where the
     * player is. Rows and pills come straight from the panel's route list.
     */
    public static String routeText(List<RouteRow> rows, int currentStep) {
        StringBuilder sb = new StringBuilder();
        if (rows == null) {
            return "";
        }
        for (int i = 0; i < rows.size(); ++i) {
            RouteRow row = rows.get(i);
            if (row == null) {
                continue;
            }
            sb.append(row.label);
            if (row.stats != null && !row.stats.isEmpty()) {
                sb.append("   ").append(row.stats);
            }
            sb.append('\n');
            for (int j = 0; j < row.pills.size(); ++j) {
                int step = j < row.steps.size() ? row.steps.get(j) : -1;
                sb.append(step >= 0 && step == currentStep ? "  ▶ " : "  - ");
                sb.append(row.pills.get(j)).append('\n');
            }
        }
        return sb.toString();
    }
}
