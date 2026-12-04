package combatsolver.sts1;

import java.util.List;

/**
 * 怪物意图确定性重放器（Move Graph + 克隆 RandomXS128）。
 *
 * - 严格按游戏内怪物顺序消费全局 aiRng，死亡敌人不再消费 RNG；
 * - 有完整图、RNG 可用（或该步不消耗 RNG）且当前节点无未建模 externalDependsOn → src="graph", certain=true；
 * - 若图存在未建模 externalDependsOn → 仍返回图推演招式（比平表更准），但显式标记 certain=false；
 * - 无图或无 RNG 或图含 unknown 标记 → 回退 EnemyIntentModel 查表，src="table-est"|"unknown", certain=false；
 * - P7：正确区分「真正空历史/未掷出开场招式（firstMove=true）」与「moveHistory 为空但已有 nextMoveByte 兜底（firstMove=false）」。
 */
final class MonsterIntentSim {

    /** 从当前快照出发重放 K 个敌方回合的意图序列（§2.3 标准接口）。 */
    static final class Forecast {
        final int turns;
        final int[][] damagePerHit; // [turnIdx 0..K-1][enemyIdx]
        final int[][] hits;
        final boolean[][] certain;
        final String[][] src;       // "graph" | "table-est" | "unknown" | "dead"
        final String[][] moveNames;
        final AiRngState endRng;

        Forecast(int turns, int enemyCount, AiRngState endRng) {
            this.turns = turns;
            this.damagePerHit = new int[turns][enemyCount];
            this.hits = new int[turns][enemyCount];
            this.certain = new boolean[turns][enemyCount];
            this.src = new String[turns][enemyCount];
            this.moveNames = new String[turns][enemyCount];
            this.endRng = endRng;
        }
    }

    /** 单个敌人推进一回合的图重放结果（供 RouteSolver 逐节点推进状态与 RNG）。 */
    static final class StepOutcome {
        final int baseDamage;
        final int hits;
        final String moveName;
        final String nextNode;
        final int nextStabCount;
        final boolean certain;
        final String src; // "graph" | "table-est" | "unknown"
        final List<String> externalDeps;
        final MonsterAiGraph.MoveDef moveDef;

        StepOutcome(int baseDamage, int hits, String moveName, String nextNode,
                    int nextStabCount, boolean certain, String src,
                    List<String> externalDeps, MonsterAiGraph.MoveDef moveDef) {
            this.baseDamage = Math.max(0, baseDamage);
            this.hits = this.baseDamage > 0 ? Math.max(1, hits) : 0;
            this.moveName = moveName;
            this.nextNode = nextNode != null ? nextNode : "ROOT";
            this.nextStabCount = Math.max(1, nextStabCount);
            this.certain = certain;
            this.src = src;
            this.externalDeps = externalDeps;
            this.moveDef = moveDef;
        }
    }

    private MonsterIntentSim() {
    }

    /** 根据当前快照初始化多阶段/循环怪物的图节点（与 javap 状态机一致）。 */
    static String initialNodeFor(String enemyId, String resolvedLastMove, String intent, int combatTurn) {
        return initialNodeFor(enemyId, resolvedLastMove, intent, combatTurn, (byte) 0, 0);
    }

    /** 带 moveByte 精确判定版本（无 moveByte 的 Hexaghost 返回 AMBIGUOUS 以诚实回退 table-est）。 */
    static String initialNodeFor(String enemyId, String resolvedLastMove, String intent,
                                 int combatTurn, byte effectiveMoveByte, int intentBase) {
        MonsterAiGraph.Graph g = MonsterAiGraph.of(enemyId);
        if (g == null) {
            return "ROOT";
        }
        if ("Hexaghost".equals(enemyId)) {
            if (effectiveMoveByte < 0) {
                return "AMBIGUOUS";
            }
            if ("ACTIVATE".equals(resolvedLastMove)) return "T2_DIVIDER";
            if ("DIVIDER".equals(resolvedLastMove) || "INFERNO".equals(resolvedLastMove)) return "ORB_0";
            if ("INFLAME".equals(resolvedLastMove)) return "ORB_4";
            int cyc = Math.max(0, combatTurn - 3) % 7;
            if ("SEAR".equals(resolvedLastMove) || "SEAR_0".equals(resolvedLastMove)
                    || "SEAR_2".equals(resolvedLastMove) || "SEAR_5".equals(resolvedLastMove)) {
                if (cyc <= 1) return "ORB_1";
                if (cyc <= 3) return "ORB_3";
                return "ORB_6";
            }
            if ("TACKLE".equals(resolvedLastMove) || "TACKLE_1".equals(resolvedLastMove)
                    || "TACKLE_4".equals(resolvedLastMove)) {
                return cyc <= 2 ? "ORB_2" : "ORB_5";
            }
            return "ORB_0";
        }
        if ("TheGuardian".equals(enemyId)) {
            if (effectiveMoveByte < 0 && combatTurn <= 1) return "OPEN_BASH";
            if ("CHARGING_UP".equals(resolvedLastMove)) return "OPEN_BASH";
            if ("FIERCE_BASH".equals(resolvedLastMove)) return "OPEN_VENT";
            if ("VENT_STEAM".equals(resolvedLastMove) || "TWIN_SLAM".equals(resolvedLastMove)) return "OPEN_WHIRL";
            if ("WHIRLWIND".equals(resolvedLastMove)) return "ROOT";
            if ("DEFENSIVE_MODE".equals(resolvedLastMove)) return "DEF_ROLL";
            if ("ROLL_ATTACK".equals(resolvedLastMove)) return "DEF_SLAM";
        }
        if ("SlimeBoss".equals(enemyId)) {
            if ("GOOP_SPRAY".equals(resolvedLastMove)) return "PREP";
            if ("PREPARING".equals(resolvedLastMove)) return "SLAM_NODE";
            return "ROOT";
        }
        if ("GremlinWizard".equals(enemyId)) {
            if ("ULTIMATE_BLAST".equals(resolvedLastMove)) return "POST_BLAST";
            return combatTurn <= 1 ? "C1" : "C2";
        }
        if ("Looter".equals(enemyId)) {
            if ("MUG".equals(resolvedLastMove) || "MUG_1".equals(resolvedLastMove) || "MUG_2".equals(resolvedLastMove)) {
                return combatTurn <= 1 ? "TURN_2" : "TURN_3";
            }
            if ("LUNGE".equals(resolvedLastMove)) return "POST_LUNGE";
            if ("SMOKE_BOMB".equals(resolvedLastMove) || "ESCAPE".equals(resolvedLastMove)) return "POST_SMOKE";
        }
        if ("Mugger".equals(enemyId)) {
            if ("MUG".equals(resolvedLastMove) || "MUG_1".equals(resolvedLastMove) || "MUG_2".equals(resolvedLastMove)) {
                return combatTurn <= 1 ? "TURN_2" : "TURN_3";
            }
            if ("BIG_SWIPE".equals(resolvedLastMove)) return "POST_SWIPE";
            if ("SMOKE_BOMB".equals(resolvedLastMove) || "ESCAPE".equals(resolvedLastMove)) return "POST_SMOKE";
        }
        if ("BanditBear".equals(enemyId)) {
            if ("BEAR_HUG".equals(resolvedLastMove) || "MAUL".equals(resolvedLastMove)) return "LUNGE_NODE";
            if ("LUNGE".equals(resolvedLastMove)) return "MAUL_NODE";
        }
        if ("BanditLeader".equals(enemyId)) {
            if ("MOCK".equals(resolvedLastMove)) return "AGONY_NODE";
            if ("AGONIZING_SLASH".equals(resolvedLastMove)) return "CROSS_NODE";
            if ("CROSS_SLASH".equals(resolvedLastMove)) return "POST_CROSS";
        }
        if ("BronzeOrb".equals(enemyId)) {
            if ("STASIS".equals(resolvedLastMove) || "SUPPORT_BEAM".equals(resolvedLastMove)) return "POST_STASIS";
            return "ROOT";
        }
        if ("Byrd".equals(enemyId)) {
            if ("STUNNED".equals(resolvedLastMove) || "HEADBUTT".equals(resolvedLastMove)) return "GROUNDED";
            return "ROOT";
        }
        if ("Chosen".equals(enemyId)) {
            if ("HEX".equals(resolvedLastMove) || "ZAP".equals(resolvedLastMove)
                    || "DRAIN".equals(resolvedLastMove) || "DEBILITATE".equals(resolvedLastMove)) {
                return "POST_HEX";
            }
            if ("POKE".equals(resolvedLastMove) || "POKE_OPEN".equals(resolvedLastMove)) {
                return combatTurn <= 1 ? "ROOT" : "POST_HEX";
            }
        }
        if ("SphericGuardian".equals(enemyId)) {
            if ("ACTIVATE".equals(resolvedLastMove)) return "ROOT";
            if (resolvedLastMove != null) return "LOOP";
        }
        if ("Exploder".equals(enemyId)) {
            if ("EXPLODE".equals(resolvedLastMove)) return "EXPLODE_NODE";
            return combatTurn <= 1 ? "TURN_2" : "EXPLODE_NODE";
        }
        if ("GiantHead".equals(enemyId)) {
            if ("IT_IS_TIME".equals(resolvedLastMove)) {
                int idx = Math.min(6, Math.max(1, combatTurn - 4));
                return "TIME_" + idx;
            }
            if (combatTurn <= 1) return "C4";
            if (combatTurn == 2) return "C3";
            if (combatTurn == 3) return "C2";
            return "TIME_0";
        }
        if ("Maw".equals(enemyId)) {
            if (resolvedLastMove != null) return "POST_ROAR";
        }
        if ("Spiker".equals(enemyId)) {
            if ("SPIKE".equals(resolvedLastMove)) return "T1";
        }
        if ("SpireGrowth".equals(enemyId)) {
            if ("CONSTRICT".equals(resolvedLastMove) || "SMASH".equals(resolvedLastMove)) return "CONSTRICTED";
        }
        if ("Transient".equals(enemyId)) {
            int idx = Math.min(6, Math.max(1, combatTurn));
            return "T" + idx;
        }
        if ("WrithingMass".equals(enemyId)) {
            if ("IMPLANT".equals(resolvedLastMove)) return "POST_IMPLANT";
        }
        if ("Lagavulin".equals(enemyId)) {
            if ("SLEEP".equals(intent) || "SLEEP".equals(resolvedLastMove)) {
                return "SLEEP";
            }
            if (resolvedLastMove != null) {
                return "AWAKE";
            }
        }
        if ("AwakenedOne".equals(enemyId)) {
            if ("DARK_ECHO".equals(resolvedLastMove) || "SLUDGE".equals(resolvedLastMove) || "TACKLE".equals(resolvedLastMove)) {
                return "FORM2";
            }
            return "ROOT";
        }
        if ("BronzeAutomaton".equals(enemyId)) {
            if ("SPAWN_ORBS".equals(resolvedLastMove)) return "C1_FLAIL";
            if ("HYPER_BEAM".equals(resolvedLastMove)) return "C6_AFTER_BEAM";
            if ("STUNNED".equals(resolvedLastMove)) return "C1_FLAIL";
            if ("FLAIL".equals(resolvedLastMove)) return ((combatTurn - 2) % 6 == 0) ? "C2_BOOST" : "C4_BOOST";
            if ("BOOST".equals(resolvedLastMove)) return ((combatTurn - 3) % 6 == 0) ? "C3_FLAIL" : "C5_BEAM";
        }
        if ("CorruptHeart".equals(enemyId)) {
            if ("DEBILITATE".equals(resolvedLastMove) || "BUFF".equals(resolvedLastMove)) return "PHASE_0";
            if ("BLOOD_SHOTS".equals(resolvedLastMove) || "ECHO".equals(resolvedLastMove)) {
                int mod = Math.max(0, combatTurn - 2) % 3;
                return mod == 0 ? "PHASE_1" : "PHASE_2";
            }
        }
        if ("SpireShield".equals(enemyId)) {
            if ("SMASH".equals(resolvedLastMove)) return "PHASE_0";
            int mod = Math.max(0, combatTurn - 1) % 3;
            return mod == 0 ? "PHASE_1" : "PHASE_2";
        }
        if ("SpireSpear".equals(enemyId)) {
            if ("SKEWER".equals(resolvedLastMove)) return "PHASE_2";
            int mod = Math.max(0, combatTurn - 1) % 3;
            return mod == 0 ? "PHASE_1" : "PHASE_0";
        }
        if (resolvedLastMove != null) {
            MonsterAiGraph.MoveDef curDef = g.moves.get(resolvedLastMove);
            if (curDef != null && curDef.nextNode != null && !"ROOT".equals(curDef.nextNode)) {
                if (!curDef.consumesRoll || g.nodes.containsKey(curDef.nextNode)) {
                    return curDef.nextNode;
                }
            }
        }
        return "ROOT";
    }

    /** 判定当前是否属于「刚进战斗、尚未掷出首回合招式（空历史且无 nextMove 兜底）」。 */
    static boolean isTrulyFirstMove(String lastMove, String prevMove, int combatTurn, int curBase, int curHits) {
        return lastMove == null && prevMove == null && combatTurn <= 1 && curBase <= 0 && curHits <= 0;
    }

    /** 兼容旧签名的单步推演入口。 */
    static StepOutcome stepEnemyByGraph(String enemyId,
                                        String currentNode,
                                        boolean firstMove,
                                        String lastMove,
                                        String prevMove,
                                        int asc,
                                        int baseAttack0,
                                        AiRngState.Cursor rngCursor) {
        return stepEnemyByGraph(enemyId, currentNode, firstMove, lastMove, prevMove,
                asc, baseAttack0, MonsterAiGraph.WalkContext.DEFAULT, rngCursor);
    }

    /**
     * 尝试沿 Move Graph 为单个存活敌人推进下一回合意图。
     * - 无图、图含 unknown、或需要 RNG 但 cursor==null → 返回 null（由调用方降级回 EnemyIntentModel 表值）；
     * - 节点存在未建模 externalDependsOn → 仍返回精确图招式，但 certain=false。
     */
    static StepOutcome stepEnemyByGraph(String enemyId,
                                        String currentNode,
                                        boolean firstMove,
                                        String lastMove,
                                        String prevMove,
                                        int asc,
                                        int baseAttack0,
                                        MonsterAiGraph.WalkContext walkCtx,
                                        AiRngState.Cursor rngCursor) {
        MonsterAiGraph.Graph graph = MonsterAiGraph.of(enemyId);
        if (graph == null || graph.hasUnknown || "AMBIGUOUS".equals(currentNode)) {
            return null;
        }
        MonsterAiGraph.WalkContext ctx = walkCtx != null ? walkCtx : MonsterAiGraph.WalkContext.DEFAULT;
        String targetNode = currentNode;
        if ((targetNode == null || "ROOT".equals(targetNode)) && lastMove != null) {
            MonsterAiGraph.MoveDef prevDef = graph.moves.get(lastMove);
            if (prevDef != null && !"ROOT".equals(prevDef.nextNode)
                    && (!prevDef.consumesRoll || graph.nodes.containsKey(prevDef.nextNode))) {
                targetNode = prevDef.nextNode;
            }
        }
        if (targetNode == null) {
            targetNode = "ROOT";
        }
        MonsterAiGraph.MoveDef nextMove = MonsterAiGraph.walk(
                graph, targetNode, firstMove, lastMove, prevMove, asc, ctx, rngCursor);
        if (nextMove == null || nextMove.unknown) {
            return null;
        }
        int nextStab = nextMove.nextStabCountFor(ctx.stabCount, asc);
        int dmg = nextMove.damageFor(asc, baseAttack0);
        int h = dmg > 0 ? Math.max(1, nextMove.hitsFor(asc, nextStab)) : 0;
        String nextNode;
        if (!nextMove.consumesRoll && !"ROOT".equals(nextMove.nextNode)) {
            nextNode = nextMove.nextNode;
        } else if (nextMove.nextNode != null && !"ROOT".equals(nextMove.nextNode)
                && graph.nodes.containsKey(nextMove.nextNode)) {
            nextNode = nextMove.nextNode;
        } else {
            // 若当前在持续子状态（如 POST_ENTANGLE / AWAKE / FORM2 / POST_HASTE / PHASE2）且招式未跳回 ROOT，保持在当前子图节点
            nextNode = ("ROOT".equals(targetNode) || !graph.nodes.containsKey(targetNode))
                    ? "ROOT" : targetNode;
        }
        List<String> extDeps = graph.effectiveExternalDeps(targetNode);
        boolean isCertain = true;
        if (extDeps != null) {
            for (String dep : extDeps) {
                if (!ctx.satisfiesExternalDep(dep)) {
                    isCertain = false;
                    break;
                }
            }
        }
        String src = isCertain ? "graph" : "graph-partial";
        return new StepOutcome(dmg, h, nextMove.name, nextNode, nextStab,
                isCertain, src, extDeps, nextMove);
    }

    /**
     * 从快照出发，重放后续 K 个敌方回合（t=0 对应“下一回合”或“空历史开场首回合”）。
     */
    static Forecast forecast(Snapshot snap, int turns) {
        int n = snap != null ? snap.enemies.size() : 0;
        int k = Math.max(0, turns);
        AiRngState initRng = (snap != null && snap.hasAiRng)
                ? new AiRngState(snap.aiRngS0, snap.aiRngS1, true)
                : AiRngState.NONE;
        AiRngState.Cursor cursor = initRng.openCursor();
        Forecast out = new Forecast(k, n, initRng);
        if (snap == null || n == 0 || k == 0) {
            return out;
        }

        String[] lastMoves = new String[n];
        String[] prevMoves = new String[n];
        String[] nodes = new String[n];
        boolean[] pendingFirstMove = new boolean[n];
        int[] cycles = new int[n];
        int[] curBases = new int[n];
        int[] curHits = new int[n];
        int[] baseAtk0 = new int[n];
        boolean[] alive = new boolean[n];
        int aliveTotal = 0;
        int totalMissingHp = 0;

        for (int i = 0; i < n; i++) {
            Snapshot.Enemy e = snap.enemies.get(i);
            alive[i] = e.alive && e.hp > 0;
            if (alive[i]) {
                aliveTotal++;
                totalMissingHp += Math.max(0, e.maxHp - e.hp);
            }
            curBases[i] = e.intentBaseDamage > 0 ? e.intentBaseDamage : e.intentDamage;
            curHits[i] = e.intentHits > 0 ? e.intentHits : (curBases[i] > 0 ? 1 : 0);
            baseAtk0[i] = e.baseAttack0;
            cycles[i] = EnemyIntentModel.initialCycle(
                    e.id, e.intent, curBases[i], curHits[i], snap.combatTurn, e.effectivePowers());
            MonsterAiGraph.Graph g = MonsterAiGraph.of(e.id);
            if (g != null) {
                byte effectiveByte = e.lastMoveByte >= 0 ? e.lastMoveByte : e.nextMoveByte;
                lastMoves[i] = g.resolveMoveName(effectiveByte, e.intent, curBases[i]);
                prevMoves[i] = g.moveNameForByte(e.prevMoveByte);
                pendingFirstMove[i] = isTrulyFirstMove(
                        lastMoves[i], prevMoves[i], snap.combatTurn, curBases[i], curHits[i]);
                nodes[i] = pendingFirstMove[i]
                        ? "ROOT"
                        : initialNodeFor(e.id, lastMoves[i], e.intent, snap.combatTurn, effectiveByte, curBases[i]);
            }
        }

        for (int t = 0; t < k; t++) {
            int simCombatTurn = snap.combatTurn + t;
            for (int i = 0; i < n; i++) {
                if (!alive[i]) {
                    out.damagePerHit[t][i] = 0;
                    out.hits[t][i] = 0;
                    out.certain[t][i] = true;
                    out.src[t][i] = "dead";
                    continue;
                }
                Snapshot.Enemy e = snap.enemies.get(i);
                int allies = Math.max(0, aliveTotal - 1);
                int stabCnt = "BookOfStabbing".equals(e.id) ? Math.max(1, cycles[i]) : 1;
                MonsterAiGraph.WalkContext wCtx = new MonsterAiGraph.WalkContext(
                        e.hp, e.maxHp, allies, totalMissingHp, stabCnt);
                StepOutcome graphRes = stepEnemyByGraph(
                        e.id, nodes[i], pendingFirstMove[i], lastMoves[i], prevMoves[i],
                        snap.ascensionLevel, baseAtk0[i], wCtx, cursor);
                pendingFirstMove[i] = false;
                if (graphRes != null) {
                    out.damagePerHit[t][i] = graphRes.baseDamage;
                    out.hits[t][i] = graphRes.hits;
                    out.certain[t][i] = graphRes.certain;
                    out.src[t][i] = graphRes.src;
                    out.moveNames[t][i] = graphRes.moveName;
                    prevMoves[i] = lastMoves[i];
                    lastMoves[i] = graphRes.moveName;
                    nodes[i] = graphRes.nextNode;
                    if ("BookOfStabbing".equals(e.id)) {
                        cycles[i] = graphRes.nextStabCount;
                    }
                    curBases[i] = graphRes.baseDamage;
                    curHits[i] = graphRes.hits;
                } else {
                    EnemyIntentModel.NextMove fallback = EnemyIntentModel.predictNextMove(
                            e.id, cycles[i], curBases[i], curHits[i], e.hp, e.maxHp,
                            simCombatTurn, snap.playerHp, snap.ascensionLevel);
                    out.damagePerHit[t][i] = fallback.baseDamage;
                    out.hits[t][i] = fallback.hits;
                    out.certain[t][i] = false;
                    out.src[t][i] = "unknown_no_history".equals(fallback.source) ? "unknown" : "table-est";
                    cycles[i] = fallback.nextCycle;
                    curBases[i] = fallback.baseDamage;
                    curHits[i] = fallback.hits;
                }
            }
        }
        AiRngState endRng = cursor != null ? cursor.snapshot() : AiRngState.NONE;
        Forecast finalOut = new Forecast(k, n, endRng);
        for (int t = 0; t < k; t++) {
            System.arraycopy(out.damagePerHit[t], 0, finalOut.damagePerHit[t], 0, n);
            System.arraycopy(out.hits[t], 0, finalOut.hits[t], 0, n);
            System.arraycopy(out.certain[t], 0, finalOut.certain[t], 0, n);
            System.arraycopy(out.src[t], 0, finalOut.src[t], 0, n);
            System.arraycopy(out.moveNames[t], 0, finalOut.moveNames[t], 0, n);
        }
        return finalOut;
    }

    /** 将 MoveDef 对应的敌人回合附加效果（格挡/加力/仪式/虚弱/易伤/脆弱/塞牌）转成 EnemyIntentModel.TurnEffect。 */
    static EnemyIntentModel.TurnEffect turnEffectOf(MonsterAiGraph.MoveDef move, int asc) {
        EnemyIntentModel.TurnEffect fx = new EnemyIntentModel.TurnEffect();
        if (move == null) {
            return fx;
        }
        fx.enemyBlockGain = move.blockFor(asc);
        fx.playerVuln = move.playerVuln;
        fx.playerWeak = move.playerWeak;
        fx.playerFrail = move.playerFrail;
        fx.addDazed = move.dazedFor(asc);
        fx.addSlimed = move.addSlimed;
        fx.addBurn = move.addBurn;
        fx.addWound = move.addWound;
        for (MonsterAiGraph.PowerGrant pg : move.powers) {
            int amt = pg.amountFor(asc);
            if (amt == 0) {
                continue;
            }
            if (PowerIds.STRENGTH.equals(pg.id)) {
                fx.enemyStrengthGain += amt;
            } else if (PowerIds.RITUAL.equals(pg.id)) {
                fx.enemyRitualGain += amt;
            } else if (PowerIds.ENRAGE.equals(pg.id)) {
                fx.enemyEnrageGain += amt;
            } else if (PowerIds.THORNS.equals(pg.id)) {
                fx.enemyThornsGain += amt;
            } else if (PowerIds.PLATED_ARMOR.equals(pg.id)) {
                fx.enemyPlatedGain += amt;
            } else if (PowerIds.METALLICIZE.equals(pg.id)) {
                fx.enemyBlockGain += amt;
            }
        }
        return fx;
    }
}
