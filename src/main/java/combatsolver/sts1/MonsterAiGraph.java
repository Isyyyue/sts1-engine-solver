package combatsolver.sts1;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 怪物显式招式图（Move Graph）加载器与不可变数据模型。
 *
 * 数据源自 `_patch/monster_graph.json`（打包进 JAR 资源 `/combatsolver/sts1/monster_graph.json`），
 * 使用纯 Java 8 内置递归下降 JSON 解析器，不引入任何第三方依赖。
 *
 * 支持：
 * - 短路条件求值（前置条件不通过绝不消费 randomBoolean RNG）；
 * - 递归重掷（reroll:lo:hi，严格对齐 TimeEater / GremlinLeader 的 getMove(aiRng.random(lo, hi))）；
 * - 显式 externalDependsOn / hasUnknown 声明，确保含未建模外部状态依赖时绝不虚报 certain=true。
 */
final class MonsterAiGraph {

    /** 走图时传入的实时战局上下文（均取自 RouteSolver / Snapshot，只读）。 */
    static final class WalkContext {
        static final WalkContext DEFAULT = new WalkContext(100, 100, 0, 0, 1, false, false);

        final int hp;
        final int maxHp;
        final int aliveAllies;    // 除自身外的存活友军数
        final int teamMissingHp;  // 全体存活怪物累计已损血量（Healer 判定用）
        final int stabCount;      // BookOfStabbing 当前多段刺击计数
        final boolean skillTrackingKnown; // 调用方是否已建模“玩家本回合打技能牌”联动（如 RouteSolver 的 Enrage）
        final boolean boardAlliesKnown;   // 调用方是否传入了真实友军数与全队掉血量

        WalkContext(int hp, int maxHp, int aliveAllies, int teamMissingHp, int stabCount) {
            this(hp, maxHp, aliveAllies, teamMissingHp, stabCount, false, true);
        }

        WalkContext(int hp, int maxHp, int aliveAllies, int teamMissingHp, int stabCount,
                    boolean skillTrackingKnown, boolean boardAlliesKnown) {
            this.hp = hp;
            this.maxHp = maxHp;
            this.aliveAllies = Math.max(0, aliveAllies);
            this.teamMissingHp = Math.max(0, teamMissingHp);
            this.stabCount = Math.max(1, stabCount);
            this.skillTrackingKnown = skillTrackingKnown;
            this.boardAlliesKnown = boardAlliesKnown;
        }

        boolean hpBelowHalf() {
            return maxHp > 0 && hp < (maxHp / 2);
        }

        /** C7（P10）：判断图声明的某个 externalDependsOn 字段是否已被当前快照/求解器捕获并建模。 */
        boolean satisfiesExternalDep(String dep) {
            if ("selfHpPercent".equals(dep)) {
                return maxHp > 0;
            }
            if ("playerPlayedSkillThisTurn".equals(dep)) {
                return skillTrackingKnown;
            }
            if ("aliveAllies".equals(dep) || "teamMissingHp".equals(dep)) {
                return boardAlliesKnown;
            }
            return false;
        }
    }

    static final class PowerGrant {
        final String id;
        final int amt;
        final int amtA2;
        final int amtA3;
        final int amtA4;
        final int amtA9;
        final int amtA17;
        final int amtA18;
        final int amtA19;

        PowerGrant(String id, int amt, int amtA2, int amtA3, int amtA4, int amtA9,
                   int amtA17, int amtA18, int amtA19) {
            this.id = id;
            this.amt = amt;
            this.amtA2 = amtA2;
            this.amtA3 = amtA3;
            this.amtA4 = amtA4;
            this.amtA9 = amtA9;
            this.amtA17 = amtA17;
            this.amtA18 = amtA18;
            this.amtA19 = amtA19;
        }

        int amountFor(int asc) {
            if (asc >= 19 && amtA19 != Integer.MIN_VALUE) return amtA19;
            if (asc >= 18 && amtA18 != Integer.MIN_VALUE) return amtA18;
            if (asc >= 17 && amtA17 != Integer.MIN_VALUE) return amtA17;
            if (asc >= 9 && amtA9 != Integer.MIN_VALUE) return amtA9;
            if (asc >= 4 && amtA4 != Integer.MIN_VALUE) return amtA4;
            if (asc >= 3 && amtA3 != Integer.MIN_VALUE) return amtA3;
            if (asc >= 2 && amtA2 != Integer.MIN_VALUE) return amtA2;
            return amt;
        }
    }

    static final class MoveDef {
        final String name;
        final byte moveByte;
        final String intent;
        final int damage;
        final int damageA2;
        final int damageA3;
        final int damageA4;
        final boolean useBaseAttack0;
        final int hits;
        final int hitsA3;
        final int hitsA4;
        final boolean useStabCount;
        final boolean incStabCount;
        final boolean incStabCountA18;
        final int block;
        final int blockA9;
        final int blockA17;
        final int blockA19;
        final int playerVuln;
        final int playerWeak;
        final int playerFrail;
        final int addDazed;
        final int addDazedA18;
        final int addSlimed;
        final int addBurn;
        final int addWound;
        final int addVoid;
        final List<PowerGrant> powers;
        final String nextNode;
        final boolean consumesRoll;
        final boolean unknown;

        MoveDef(String name, byte moveByte, String intent,
                int damage, int damageA2, int damageA3, int damageA4, boolean useBaseAttack0,
                int hits, int hitsA3, int hitsA4,
                boolean useStabCount, boolean incStabCount, boolean incStabCountA18,
                int block, int blockA9, int blockA17, int blockA19,
                int playerVuln, int playerWeak, int playerFrail,
                int addDazed, int addDazedA18, int addSlimed, int addBurn, int addWound, int addVoid,
                List<PowerGrant> powers, String nextNode, boolean consumesRoll, boolean unknown) {
            this.name = name;
            this.moveByte = moveByte;
            this.intent = intent;
            this.damage = damage;
            this.damageA2 = damageA2;
            this.damageA3 = damageA3;
            this.damageA4 = damageA4;
            this.useBaseAttack0 = useBaseAttack0;
            this.hits = hits;
            this.hitsA3 = hitsA3;
            this.hitsA4 = hitsA4;
            this.useStabCount = useStabCount;
            this.incStabCount = incStabCount;
            this.incStabCountA18 = incStabCountA18;
            this.block = block;
            this.blockA9 = blockA9;
            this.blockA17 = blockA17;
            this.blockA19 = blockA19;
            this.playerVuln = playerVuln;
            this.playerWeak = playerWeak;
            this.playerFrail = playerFrail;
            this.addDazed = addDazed;
            this.addDazedA18 = addDazedA18;
            this.addSlimed = addSlimed;
            this.addBurn = addBurn;
            this.addWound = addWound;
            this.addVoid = addVoid;
            this.powers = Collections.unmodifiableList(powers);
            this.nextNode = (nextNode != null && !nextNode.isEmpty()) ? nextNode : "ROOT";
            this.consumesRoll = consumesRoll;
            this.unknown = unknown;
        }

        int damageFor(int asc, int baseAttack0) {
            if (useBaseAttack0 && baseAttack0 > 0) {
                return baseAttack0;
            }
            if (asc >= 4 && damageA4 >= 0) {
                return damageA4;
            }
            if (asc >= 3 && damageA3 >= 0) {
                return damageA3;
            }
            if (asc >= 2 && damageA2 >= 0) {
                return damageA2;
            }
            return Math.max(0, damage);
        }

        int hitsFor(int asc, int nextStabCount) {
            if (useStabCount) {
                return Math.max(1, nextStabCount);
            }
            if (asc >= 4 && hitsA4 > 0) {
                return hitsA4;
            }
            if (asc >= 3 && hitsA3 > 0) {
                return hitsA3;
            }
            return Math.max(0, hits);
        }

        int blockFor(int asc) {
            if (asc >= 19 && blockA19 >= 0) return blockA19;
            if (asc >= 17 && blockA17 >= 0) return blockA17;
            if (asc >= 9 && blockA9 >= 0) return blockA9;
            return Math.max(0, block);
        }

        int dazedFor(int asc) {
            if (asc >= 18 && addDazedA18 >= 0) {
                return addDazedA18;
            }
            return Math.max(0, addDazed);
        }

        int nextStabCountFor(int curStabCount, int asc) {
            int base = Math.max(1, curStabCount);
            if (incStabCount) {
                return base + 1;
            }
            if (incStabCountA18 && asc >= 18) {
                return base + 1;
            }
            return base;
        }
    }

    static final class CaseRule {
        final String expr;
        final String[] terms;
        final String targetMove;
        final String javapRef;

        CaseRule(String expr, String targetMove, String javapRef) {
            this.expr = expr != null ? expr.trim() : "always";
            if ("always".equals(this.expr) || this.expr.isEmpty()) {
                this.terms = new String[0];
            } else {
                String[] raw = this.expr.split("&&");
                this.terms = new String[raw.length];
                for (int i = 0; i < raw.length; i++) {
                    this.terms[i] = raw[i].trim();
                }
            }
            this.targetMove = targetMove;
            this.javapRef = javapRef;
        }
    }

    static final class Node {
        final String name;
        final String type;
        final String rollExpr;
        final List<CaseRule> cases;
        /** 若非 null，覆盖图级 externalDependsOn（空列表表示该节点已无外部未建模依赖）。 */
        final List<String> externalDependsOnOverride;

        Node(String name, String type, String rollExpr, List<CaseRule> cases,
             List<String> externalDependsOnOverride) {
            this.name = name;
            this.type = type;
            this.rollExpr = rollExpr;
            this.cases = Collections.unmodifiableList(cases);
            this.externalDependsOnOverride = externalDependsOnOverride != null
                    ? Collections.unmodifiableList(externalDependsOnOverride) : null;
        }
    }

    static final class Graph {
        final String id;
        final String openingMove;
        final Map<String, Node> nodes;
        final Map<String, MoveDef> moves;
        final Map<Byte, String> byteToMove;
        final boolean hasUnknown;
        final List<String> externalDependsOn;

        Graph(String id, String openingMove, Map<String, Node> nodes, Map<String, MoveDef> moves,
              boolean hasUnknown, List<String> externalDependsOn) {
            this.id = id;
            this.openingMove = openingMove;
            this.nodes = Collections.unmodifiableMap(nodes);
            this.moves = Collections.unmodifiableMap(moves);
            Map<Byte, String> rev = new HashMap<Byte, String>();
            for (MoveDef m : moves.values()) {
                if (m.moveByte >= 0) {
                    String existing = rev.get(m.moveByte);
                    if (existing == null || m.name.length() < existing.length()
                            || (m.name.length() == existing.length() && m.name.compareTo(existing) < 0)) {
                        rev.put(m.moveByte, m.name);
                    }
                }
            }
            this.byteToMove = Collections.unmodifiableMap(rev);
            this.hasUnknown = hasUnknown;
            this.externalDependsOn = Collections.unmodifiableList(externalDependsOn);
        }

        /** 返回指定节点当前生效的未建模外部状态依赖列表。 */
        List<String> effectiveExternalDeps(String nodeName) {
            Node node = nodes.get(nodeName != null ? nodeName : "ROOT");
            if (node == null) {
                node = nodes.get("ROOT");
            }
            if (node != null && node.externalDependsOnOverride != null) {
                return node.externalDependsOnOverride;
            }
            return externalDependsOn;
        }

        String moveNameForByte(byte b) {
            return b >= 0 ? byteToMove.get(b) : null;
        }

        /** 根据快照字段推断当前所处招式名（优先用 moveByte，其次按意图匹配）。 */
        String resolveMoveName(byte moveByte, String intent, int intentBase) {
            String byByte = moveNameForByte(moveByte);
            if (byByte != null) {
                return byByte;
            }
            if (intent != null && !intent.isEmpty() && !"NONE".equals(intent)) {
                MoveDef matched = null;
                int matches = 0;
                for (MoveDef m : moves.values()) {
                    if (intent.equals(m.intent)) {
                        matched = m;
                        matches++;
                    }
                }
                if (matches == 1 && matched != null) {
                    return matched.name;
                }
                if (matches > 1 && intentBase > 0) {
                    MoveDef closest = null;
                    int bestDiff = Integer.MAX_VALUE;
                    for (MoveDef m : moves.values()) {
                        if (intent.equals(m.intent)) {
                            int d0 = Math.abs(m.damage - intentBase);
                            int d2 = m.damageA2 >= 0 ? Math.abs(m.damageA2 - intentBase) : Integer.MAX_VALUE;
                            int d3 = m.damageA3 >= 0 ? Math.abs(m.damageA3 - intentBase) : Integer.MAX_VALUE;
                            int d4 = m.damageA4 >= 0 ? Math.abs(m.damageA4 - intentBase) : Integer.MAX_VALUE;
                            int diff = Math.min(Math.min(d0, d2), Math.min(d3, d4));
                            if (diff < bestDiff) {
                                bestDiff = diff;
                                closest = m;
                            }
                        }
                    }
                    if (closest != null) {
                        return closest.name;
                    }
                }
            }
            return null;
        }
    }

    private static final Map<String, Graph> REGISTRY = new HashMap<String, Graph>();
    private static int UNIQUE_COUNT = 0;

    static {
        loadGraphs();
    }

    private MonsterAiGraph() {
    }

    static Graph of(String enemyId) {
        return enemyId == null ? null : REGISTRY.get(enemyId);
    }

    static int graphCount() {
        return UNIQUE_COUNT;
    }

    /** 兼容旧签名的 walk 入口（使用默认 WalkContext）。 */
    static MoveDef walk(Graph graph, String nodeName, boolean firstMove,
                        String lastMove, String prevMove, int asc,
                        AiRngState.Cursor rng) {
        return walk(graph, nodeName, firstMove, lastMove, prevMove, asc, WalkContext.DEFAULT, rng);
    }

    /**
     * 沿招式图走一步：
     * - 若当前 nodeName 直接匹配 moves 中的固定招式（如 AcidSlime_S 的 LICK/TACKLE，consumesRoll=false），不消费 RNG；
     * - 否则按节点类型消费一次 random(99)（与 AbstractMonster.rollMove() 一致），再按源码顺序短路求值条件表达式。
     */
    static MoveDef walk(Graph graph, String nodeName, boolean firstMove,
                        String lastMove, String prevMove, int asc,
                        WalkContext ctx, AiRngState.Cursor rng) {
        if (graph == null) {
            return null;
        }
        if (nodeName != null && !"ROOT".equals(nodeName) && !graph.nodes.containsKey(nodeName)) {
            MoveDef direct = graph.moves.get(nodeName);
            if (direct != null) {
                return direct;
            }
        }
        Node node = graph.nodes.get(nodeName != null ? nodeName : "ROOT");
        if (node == null) {
            node = graph.nodes.get("ROOT");
        }
        if (node == null) {
            return null;
        }
        int roll = 0;
        if ("random".equals(node.type)) {
            if (rng == null) {
                return null;
            }
            roll = rng.random(99);
        } else if ("random_bool".equals(node.type)) {
            if (rng == null) {
                return null;
            }
        }
        return evaluateCases(graph, node, roll, firstMove, lastMove, prevMove, asc,
                ctx != null ? ctx : WalkContext.DEFAULT, rng, 0);
    }

    /** 使用显式给定 roll（供离线探针验证“给定 roll + lastMove → 期望 move”）。 */
    static MoveDef walkWithExplicitRoll(Graph graph, int roll, boolean firstMove,
                                        String lastMove, String prevMove, int asc,
                                        AiRngState.Cursor extraRng) {
        return walkWithExplicitRoll(graph, "ROOT", roll, firstMove, lastMove, prevMove, asc,
                WalkContext.DEFAULT, extraRng);
    }

    /** 使用显式给定 node + roll + WalkContext（支持多阶段/HP阈值/友军条件探针校验）。 */
    static MoveDef walkWithExplicitRoll(Graph graph, String nodeName, int roll, boolean firstMove,
                                        String lastMove, String prevMove, int asc,
                                        WalkContext ctx, AiRngState.Cursor extraRng) {
        if (graph == null) {
            return null;
        }
        Node node = graph.nodes.get(nodeName != null ? nodeName : "ROOT");
        if (node == null) {
            node = graph.nodes.get("ROOT");
        }
        if (node == null) {
            return null;
        }
        return evaluateCases(graph, node, roll, firstMove, lastMove, prevMove, asc,
                ctx != null ? ctx : WalkContext.DEFAULT, extraRng, 0);
    }

    private static MoveDef evaluateCases(Graph graph, Node node, int roll, boolean firstMove,
                                         String lastMove, String prevMove, int asc,
                                         WalkContext ctx, AiRngState.Cursor rng, int depth) {
        if (depth > 8) {
            return null;
        }
        for (CaseRule rule : node.cases) {
            if (matchesRule(rule, roll, firstMove, lastMove, prevMove, asc, ctx, rng)) {
                if (rule.targetMove != null && rule.targetMove.startsWith("reroll:")) {
                    if (rng == null) {
                        return null;
                    }
                    String[] parts = rule.targetMove.split(":");
                    if (parts.length == 3) {
                        int lo = parseIntSafe(parts[1], 0);
                        int hi = parseIntSafe(parts[2], 99);
                        int nextRoll = lo == 0 ? rng.random(hi) : rng.random(lo, hi);
                        return evaluateCases(graph, node, nextRoll, firstMove, lastMove, prevMove,
                                asc, ctx, rng, depth + 1);
                    }
                    return null;
                }
                return graph.moves.get(rule.targetMove);
            }
        }
        return null;
    }

    private static boolean matchesRule(CaseRule rule, int roll, boolean firstMove,
                                       String lastMove, String prevMove, int asc,
                                       WalkContext ctx, AiRngState.Cursor rng) {
        if (rule.terms.length == 0) {
            return true;
        }
        for (String term : rule.terms) {
            if ("firstMove".equals(term)) {
                if (!firstMove) return false;
            } else if ("!firstMove".equals(term)) {
                if (firstMove) return false;
            } else if ("hpBelowHalf".equals(term)) {
                if (!ctx.hpBelowHalf()) return false;
            } else if ("!hpBelowHalf".equals(term)) {
                if (ctx.hpBelowHalf()) return false;
            } else if (term.startsWith("asc>=")) {
                if (asc < parseIntSafe(term.substring(5), 0)) return false;
            } else if (term.startsWith("asc<")) {
                if (asc >= parseIntSafe(term.substring(4), 0)) return false;
            } else if (term.startsWith("roll<=")) {
                if (roll > parseIntSafe(term.substring(6), 0)) return false;
            } else if (term.startsWith("roll<")) {
                if (roll >= parseIntSafe(term.substring(5), 0)) return false;
            } else if (term.startsWith("roll>=")) {
                if (roll < parseIntSafe(term.substring(6), 0)) return false;
            } else if (term.startsWith("lastMove==")) {
                if (!term.substring(10).equals(lastMove)) return false;
            } else if (term.startsWith("lastMove!=")) {
                if (term.substring(10).equals(lastMove)) return false;
            } else if (term.startsWith("lastMoveBefore==")) {
                if (!term.substring(16).equals(prevMove)) return false;
            } else if (term.startsWith("lastMoveBefore!=")) {
                if (term.substring(16).equals(prevMove)) return false;
            } else if (term.startsWith("lastTwoMoves==")) {
                String wanted = term.substring(14);
                if (!(wanted.equals(lastMove) && wanted.equals(prevMove))) return false;
            } else if (term.startsWith("lastTwoMoves!=")) {
                String forbidden = term.substring(14);
                if (forbidden.equals(lastMove) && forbidden.equals(prevMove)) return false;
            } else if (term.startsWith("aliveAllies>=")) {
                if (ctx.aliveAllies < parseIntSafe(term.substring(13), 0)) return false;
            } else if (term.startsWith("aliveAllies>")) {
                if (ctx.aliveAllies <= parseIntSafe(term.substring(12), 0)) return false;
            } else if (term.startsWith("aliveAllies==")) {
                if (ctx.aliveAllies != parseIntSafe(term.substring(13), 0)) return false;
            } else if (term.startsWith("aliveAllies<")) {
                if (ctx.aliveAllies >= parseIntSafe(term.substring(12), 0)) return false;
            } else if (term.startsWith("teamMissingHp>")) {
                if (ctx.teamMissingHp <= parseIntSafe(term.substring(14), 0)) return false;
            } else if ("randomBoolean()".equals(term)) {
                if (rng == null || !rng.randomBoolean()) return false;
            } else if (term.startsWith("randomBoolean(") && term.endsWith(")")) {
                if (rng == null) return false;
                float p = parseFloatSafe(term.substring(14, term.length() - 1), 0.5f);
                if (!rng.randomBoolean(p)) return false;
            } else {
                return false;
            }
        }
        return true;
    }

    // ---------------- 加载与轻量 JSON 解析 ----------------

    private static void loadGraphs() {
        String jsonText = readResourceText();
        if (jsonText == null || jsonText.isEmpty()) {
            return;
        }
        try {
            Object rootObj = new MiniJson(jsonText).parseValue();
            if (!(rootObj instanceof Map)) {
                return;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> root = (Map<String, Object>) rootObj;
            Object monstersObj = root.get("monsters");
            if (!(monstersObj instanceof List)) {
                return;
            }
            for (Object item : (List<?>) monstersObj) {
                if (!(item instanceof Map)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> m = (Map<String, Object>) item;
                Graph g = parseGraph(m);
                if (g != null && g.id != null) {
                    REGISTRY.put(g.id, g);
                    UNIQUE_COUNT++;
                    Object aliasesObj = m.get("aliases");
                    if (aliasesObj instanceof List) {
                        for (Object a : (List<?>) aliasesObj) {
                            if (a instanceof String && !((String) a).isEmpty()) {
                                REGISTRY.put((String) a, g);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // 解析异常时不崩溃，降级回 EnemyIntentModel 手写表
        }
    }

    @SuppressWarnings("unchecked")
    private static Graph parseGraph(Map<String, Object> m) {
        String id = asStr(m.get("id"));
        if (id == null) {
            return null;
        }
        String openingMove = null;
        if (m.get("opening") instanceof Map) {
            openingMove = asStr(((Map<String, Object>) m.get("opening")).get("move"));
        }
        boolean hasUnknown = asBool(m.get("unknown"), false) || asBool(m.get("hasUnknown"), false);
        List<String> externalDeps = asStrList(m.get("externalDependsOn"));

        Map<String, Node> nodes = new HashMap<String, Node>();
        if (m.get("nodes") instanceof List) {
            for (Object no : (List<?>) m.get("nodes")) {
                if (!(no instanceof Map)) {
                    continue;
                }
                Map<String, Object> nm = (Map<String, Object>) no;
                String nodeName = asStr(nm.get("node"));
                String type = asStr(nm.get("type"));
                String rollExpr = asStr(nm.get("roll"));
                List<String> nodeExtOverride = nm.containsKey("externalDependsOn")
                        ? asStrList(nm.get("externalDependsOn")) : null;
                List<CaseRule> cases = new ArrayList<CaseRule>();
                if (nm.get("cases") instanceof List) {
                    for (Object co : (List<?>) nm.get("cases")) {
                        if (!(co instanceof Map)) {
                            continue;
                        }
                        Map<String, Object> cm = (Map<String, Object>) co;
                        cases.add(new CaseRule(asStr(cm.get("if")), asStr(cm.get("to")), asStr(cm.get("javap"))));
                    }
                }
                if (nodeName != null) {
                    nodes.put(nodeName, new Node(nodeName, type, rollExpr, cases, nodeExtOverride));
                }
            }
        }

        Map<String, MoveDef> moves = new HashMap<String, MoveDef>();
        if (m.get("moves") instanceof Map) {
            Map<String, Object> mm = (Map<String, Object>) m.get("moves");
            for (Map.Entry<String, Object> entry : mm.entrySet()) {
                if (!(entry.getValue() instanceof Map)) {
                    continue;
                }
                String mvName = entry.getKey();
                Map<String, Object> mv = (Map<String, Object>) entry.getValue();
                List<PowerGrant> powers = new ArrayList<PowerGrant>();
                if (mv.get("powers") instanceof List) {
                    for (Object po : (List<?>) mv.get("powers")) {
                        if (!(po instanceof Map)) {
                            continue;
                        }
                        Map<String, Object> pm = (Map<String, Object>) po;
                        powers.add(new PowerGrant(
                                asStr(pm.get("id")),
                                asInt(pm.get("amt"), 0),
                                asInt(pm.get("amt_a2"), Integer.MIN_VALUE),
                                asInt(pm.get("amt_a3"), Integer.MIN_VALUE),
                                asInt(pm.get("amt_a4"), Integer.MIN_VALUE),
                                asInt(pm.get("amt_a9"), Integer.MIN_VALUE),
                                asInt(pm.get("amt_a17"), Integer.MIN_VALUE),
                                asInt(pm.get("amt_a18"), Integer.MIN_VALUE),
                                asInt(pm.get("amt_a19"), Integer.MIN_VALUE)));
                    }
                }
                boolean mvUnknown = asBool(mv.get("unknown"), false);
                if (mvUnknown) {
                    hasUnknown = true;
                }
                moves.put(mvName, new MoveDef(
                        mvName,
                        (byte) asInt(mv.get("byte"), -1),
                        asStr(mv.get("intent")),
                        asInt(mv.get("damage"), 0),
                        asInt(mv.get("damage_a2"), -1),
                        asInt(mv.get("damage_a3"), -1),
                        asInt(mv.get("damage_a4"), -1),
                        asBool(mv.get("use_base_attack0"), false),
                        asInt(mv.get("hits"), 0),
                        asInt(mv.get("hits_a3"), -1),
                        asInt(mv.get("hits_a4"), -1),
                        asBool(mv.get("use_stab_count"), false),
                        asBool(mv.get("inc_stab_count"), false),
                        asBool(mv.get("inc_stab_count_a18"), false),
                        asInt(mv.get("block"), 0),
                        asInt(mv.get("block_a9"), -1),
                        asInt(mv.get("block_a17"), -1),
                        asInt(mv.get("block_a19"), -1),
                        asInt(mv.get("player_vuln"), 0),
                        asInt(mv.get("player_weak"), 0),
                        asInt(mv.get("player_frail"), 0),
                        asInt(mv.get("add_dazed"), 0),
                        asInt(mv.get("add_dazed_a18"), -1),
                        asInt(mv.get("add_slimed"), 0),
                        asInt(mv.get("add_burn"), 0),
                        asInt(mv.get("add_wound"), 0),
                        asInt(mv.get("add_void"), 0),
                        powers,
                        asStr(mv.get("next")),
                        asBool(mv.get("consumes_roll"), true),
                        mvUnknown));
            }
        }
        return new Graph(id, openingMove, nodes, moves, hasUnknown, externalDeps);
    }

    private static List<String> asStrList(Object o) {
        List<String> out = new ArrayList<String>();
        if (o instanceof List) {
            for (Object item : (List<?>) o) {
                if (item instanceof String && !((String) item).isEmpty()) {
                    out.add((String) item);
                }
            }
        }
        return out;
    }

    private static String readResourceText() {
        InputStream in = MonsterAiGraph.class.getResourceAsStream("monster_graph.json");
        if (in == null) {
            File local = new File("_patch" + File.separator + "monster_graph.json");
            if (local.exists()) {
                try {
                    in = new FileInputStream(local);
                } catch (Throwable ignored) {
                    in = null;
                }
            }
        }
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable ignored) {
            return null;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String asStr(Object o) { return o instanceof String ? (String) o : null; }
    private static int asInt(Object o, int def) { return o instanceof Number ? ((Number) o).intValue() : def; }
    private static boolean asBool(Object o, boolean def) { return o instanceof Boolean ? (Boolean) o : def; }
    private static int parseIntSafe(String s, int def) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable ignored) { return def; }
    }
    private static float parseFloatSafe(String s, float def) {
        try { return Float.parseFloat(s.trim()); } catch (Throwable ignored) { return def; }
    }

    /** 零依赖极简 JSON 解析器（只支持标准 JSON object/array/string/number/boolean/null）。 */
    private static final class MiniJson {
        private final String s;
        private int pos;

        MiniJson(String s) {
            this.s = s;
        }

        Object parseValue() {
            skipWs();
            if (pos >= s.length()) {
                return null;
            }
            char c = s.charAt(pos);
            if (c == '{') return parseObject();
            if (c == '[') return parseArray();
            if (c == '"') return parseString();
            if (c == 't' && s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (c == 'f' && s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (c == 'n' && s.startsWith("null", pos)) { pos += 4; return null; }
            return parseNumber();
        }

        private Map<String, Object> parseObject() {
            pos++; // '{'
            Map<String, Object> map = new HashMap<String, Object>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == '}') { pos++; return map; }
            while (pos < s.length()) {
                skipWs();
                String key = parseString();
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ':') pos++;
                Object val = parseValue();
                map.put(key, val);
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') { pos++; continue; }
                if (pos < s.length() && s.charAt(pos) == '}') { pos++; break; }
                break;
            }
            return map;
        }

        private List<Object> parseArray() {
            pos++; // '['
            List<Object> list = new ArrayList<Object>();
            skipWs();
            if (pos < s.length() && s.charAt(pos) == ']') { pos++; return list; }
            while (pos < s.length()) {
                list.add(parseValue());
                skipWs();
                if (pos < s.length() && s.charAt(pos) == ',') { pos++; continue; }
                if (pos < s.length() && s.charAt(pos) == ']') { pos++; break; }
                break;
            }
            return list;
        }

        private String parseString() {
            pos++; // '"'
            StringBuilder sb = new StringBuilder();
            while (pos < s.length()) {
                char c = s.charAt(pos++);
                if (c == '"') break;
                if (c == '\\' && pos < s.length()) {
                    char e = s.charAt(pos++);
                    if (e == 'n') sb.append('\n');
                    else if (e == 'r') sb.append('\r');
                    else if (e == 't') sb.append('\t');
                    else if (e == 'u' && pos + 4 <= s.length()) {
                        sb.append((char) Integer.parseInt(s.substring(pos, pos + 4), 16));
                        pos += 4;
                    } else {
                        sb.append(e);
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        private Number parseNumber() {
            int start = pos;
            if (pos < s.length() && s.charAt(pos) == '-') pos++;
            boolean isFloat = false;
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c >= '0' && c <= '9') {
                    pos++;
                } else if (c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                    if (pos == start && c == '-') { pos++; continue; }
                    if (c == '.' || c == 'e' || c == 'E') isFloat = true;
                    pos++;
                } else {
                    break;
                }
            }
            String num = s.substring(start, pos);
            return isFloat ? Double.valueOf(Double.parseDouble(num)) : Long.valueOf(Long.parseLong(num));
        }

        private void skipWs() {
            while (pos < s.length()) {
                char c = s.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') pos++;
                else break;
            }
        }
    }
}
