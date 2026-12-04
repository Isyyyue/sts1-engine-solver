package sts1solver.bench;

import com.megacrit.cardcrawl.cards.AbstractCard;
import com.megacrit.cardcrawl.cards.CardGroup;
import com.megacrit.cardcrawl.characters.AbstractPlayer;
import com.megacrit.cardcrawl.dungeons.AbstractDungeon;
import com.megacrit.cardcrawl.monsters.AbstractMonster;
import com.megacrit.cardcrawl.potions.AbstractPotion;
import com.megacrit.cardcrawl.potions.PotionSlot;
import com.megacrit.cardcrawl.powers.AbstractPower;
import com.megacrit.cardcrawl.relics.AbstractRelic;
import sts1solver.search.Solver;
import sts1solver.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;

/**
 * Layer A 自动高难战局录制器：
 *
 * <p>当实战求解遇到 {@code no-win}（未找到胜线）或高扣血（{@code hpLoss >= 25}）战局时，
 * 自动导出轻量自包含 JSON 快照到 {@code %USERPROFILE%/sts1-engine-solver/recorded-fights/}，
 * 供离线多角色无头基准测试器（{@code tools/bench.ps1}）直接回放复现与参数自我优化。
 */
public final class FightRecorder {

    private static final int MAX_RECORDED_FILES = 60;
    private static String lastRecordedKey = "";

    private FightRecorder() {
    }

    /** 在主线程采纳求解结果后调用；仅在 no-win 或 hpLoss>=25 时写盘，耗时 <1ms 且永不抛异常。 */
    public static void maybeRecord(Solver.Result r, String boardDigest) {
        if (r == null) {
            return;
        }
        boolean tough = (!r.win && !r.escaped) || r.hpLoss >= 25;
        if (!tough) {
            return;
        }
        try {
            AbstractPlayer p = AbstractDungeon.player;
            if (p == null || AbstractDungeon.getMonsters() == null) {
                return;
            }
            String dedupeKey = (boardDigest == null ? "" : boardDigest) + "|" + r.win + "|" + r.hpLoss;
            if (dedupeKey.equals(lastRecordedKey)) {
                return;
            }
            lastRecordedKey = dedupeKey;

            File dir = new File(new File(System.getProperty("user.home"), "sts1-engine-solver"), "recorded-fights");
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            trimOldFiles(dir);

            String charName = p.chosenClass == null ? "UNKNOWN" : p.chosenClass.name();
            String monKey = firstLivingMonsterId();
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date());
            String tag = (!r.win && !r.escaped) ? "nowin" : ("loss" + r.hpLoss);
            String fileName = stamp + "-" + charName + "-A" + AbstractDungeon.ascensionLevel
                    + "-" + sanitize(monKey) + "-" + tag + ".json";
            File out = new File(dir, fileName);

            String json = buildJson(p, r);
            OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8);
            try {
                w.write(json);
            } finally {
                w.close();
            }
            Log.info("fight recorder: saved tough encounter -> " + out.getName());
        } catch (Throwable ignored) {
        }
    }

    private static String firstLivingMonsterId() {
        try {
            ArrayList<AbstractMonster> ms = AbstractDungeon.getMonsters().monsters;
            for (int i = 0; i < ms.size(); i++) {
                AbstractMonster m = ms.get(i);
                if (m != null && !m.isDeadOrEscaped() && m.id != null) {
                    return m.id;
                }
            }
        } catch (Throwable ignored) {
        }
        return "Encounter";
    }

    private static String sanitize(String s) {
        if (s == null || s.isEmpty()) return "Unknown";
        return s.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    private static void trimOldFiles(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length < MAX_RECORDED_FILES) {
            return;
        }
        java.util.Arrays.sort(files, new java.util.Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        int remove = files.length - MAX_RECORDED_FILES + 5;
        for (int i = 0; i < remove && i < files.length; i++) {
            files[i].delete();
        }
    }

    private static String buildJson(AbstractPlayer p, Solver.Result r) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("{\n");
        sb.append("  \"character\": ").append(q(p.chosenClass == null ? "IRONCLAD" : p.chosenClass.name())).append(",\n");
        sb.append("  \"ascension\": ").append(AbstractDungeon.ascensionLevel).append(",\n");
        sb.append("  \"act\": ").append(AbstractDungeon.actNum).append(",\n");
        sb.append("  \"floor\": ").append(AbstractDungeon.floorNum).append(",\n");
        sb.append("  \"hp\": ").append(p.currentHealth).append(",\n");
        sb.append("  \"maxHp\": ").append(p.maxHealth).append(",\n");
        sb.append("  \"energyMaster\": ").append(p.energy == null ? 3 : p.energy.energyMaster).append(",\n");
        sb.append("  \"maxOrbs\": ").append(p.masterMaxOrbs).append(",\n");
        sb.append("  \"observedWin\": ").append(r.win).append(",\n");
        sb.append("  \"observedHpLoss\": ").append(r.hpLoss).append(",\n");
        sb.append("  \"observedTurns\": ").append(r.predictedTurns).append(",\n");
        sb.append("  \"observedNodes\": ").append(r.totalNodes).append(",\n");
        sb.append("  \"relics\": [");
        if (p.relics != null) {
            for (int i = 0; i < p.relics.size(); i++) {
                AbstractRelic rl = p.relics.get(i);
                if (i > 0) sb.append(", ");
                sb.append(q(rl == null ? "" : rl.relicId));
            }
        }
        sb.append("],\n");
        sb.append("  \"potions\": [");
        if (p.potions != null) {
            boolean first = true;
            for (int i = 0; i < p.potions.size(); i++) {
                AbstractPotion pot = p.potions.get(i);
                if (pot == null || pot instanceof PotionSlot) continue;
                if (!first) sb.append(", ");
                first = false;
                sb.append(q(pot.ID));
            }
        }
        sb.append("],\n");
        sb.append("  \"hand\": "); appendCards(sb, p.hand); sb.append(",\n");
        sb.append("  \"drawPile\": "); appendCards(sb, p.drawPile); sb.append(",\n");
        sb.append("  \"discardPile\": "); appendCards(sb, p.discardPile); sb.append(",\n");
        sb.append("  \"monsters\": [");
        ArrayList<AbstractMonster> ms = AbstractDungeon.getMonsters().monsters;
        boolean firstM = true;
        for (int i = 0; i < ms.size(); i++) {
            AbstractMonster m = ms.get(i);
            if (m == null || m.isDeadOrEscaped()) continue;
            if (!firstM) sb.append(", ");
            firstM = false;
            sb.append("{\"id\": ").append(q(m.id))
                    .append(", \"hp\": ").append(m.currentHealth)
                    .append(", \"maxHp\": ").append(m.maxHealth)
                    .append(", \"powers\": {");
            if (m.powers != null) {
                for (int k = 0; k < m.powers.size(); k++) {
                    AbstractPower pw = m.powers.get(k);
                    if (k > 0) sb.append(", ");
                    sb.append(q(pw.ID)).append(": ").append(pw.amount);
                }
            }
            sb.append("}}");
        }
        sb.append("]\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static void appendCards(StringBuilder sb, CardGroup g) {
        sb.append('[');
        if (g != null && g.group != null) {
            for (int i = 0; i < g.group.size(); i++) {
                AbstractCard c = g.group.get(i);
                if (i > 0) sb.append(", ");
                String spec = (c == null ? "" : c.cardID) + (c != null && c.upgraded ? "+" : "");
                sb.append(q(spec));
            }
        }
        sb.append(']');
    }

    private static String q(String s) {
        if (s == null) return "\"\"";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
