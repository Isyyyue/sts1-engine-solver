package combatsolver.sts1;

import java.util.HashMap;
import java.util.Map;

/**
 * 一代全怪物意图与回合结算模型（基于 _patch/monsters.json 与 desktop-1.0.jar 全部 67 只怪物提炼）：
 * - Tier A：Act 1–4 全部精英、Boss 与关键成长怪的确定性/半确定性出招循环与回合附加效果
 *   （地精大块头、乐加维林、哨卫、邪教徒、六火亡魂、守护者、史莱姆老大、地精法师、大颚虫、真菌兽、
 *    扎人书、奴隶贩子、地精首领、铜人、第一勇士、收藏家、巨人头、天罚、爬虫术士、匕首、爆炸球、
 *    尖刺球、甜圈、八体、觉醒者、时间吞噬者、过渡体、尖塔之盾、尖塔之矛、腐化之心）。
 * - Tier B：其余 35+ 只常规小怪的精准代表攻击表（取代盲猜 base=10）。
 *
 * 所有跨回合预测仍由调用方显式标为 estimated=true，遵守“不把估计伪装成确定值”原则。
 */
final class EnemyIntentModel {

    /** 怪物默认攻击剖面（当本回合非攻击意图且未观测过攻击时用于下回合预测）。 */
    static final class AttackProfile {
        final int baseLow;
        final int baseHigh; // 高进阶（A2+/A3+/A4+）数值
        final int highAscThreshold;
        final int hits;

        AttackProfile(int baseLow, int baseHigh, int highAscThreshold, int hits) {
            this.baseLow = baseLow;
            this.baseHigh = baseHigh;
            this.highAscThreshold = highAscThreshold;
            this.hits = Math.max(1, hits);
        }

        int baseFor(int asc) {
            return asc >= highAscThreshold ? baseHigh : baseLow;
        }
    }

    /** 怪物执行当前回合非攻击/附带动作后的状态变化（传回 RouteSolver 结算）。 */
    static final class TurnEffect {
        int addWound;
        int addDazed;
        int addBurn;
        int addSlimed;
        int enemyBlockGain;
        int enemyStrengthGain;
        int enemyThornsGain;
        int enemyPlatedGain;
        int enemyIntangibleSet = -1;
        int enemyEnrageGain;
        int enemyRitualGain;
        boolean clearEnemyMetallicize;
        int playerVuln;
        int playerWeak;
        int playerFrail;
        int playerStrDelta;
        int playerDexDelta;
        int playerConstricted;
    }

    /** 预测的下一回合意图 + 相位 + 图重放确定性标记。 */
    static final class NextMove {
        int baseDamage;
        int hits;
        int nextCycle;
        String source;
        boolean estimated;
        boolean certain;
        String moveName;
        String nextNode;

        NextMove(int baseDamage, int hits, int nextCycle, String source, boolean estimated) {
            this(baseDamage, hits, nextCycle, source, estimated, false, null, "ROOT");
        }

        NextMove(int baseDamage, int hits, int nextCycle, String source,
                 boolean estimated, boolean certain, String moveName, String nextNode) {
            this.baseDamage = Math.max(0, baseDamage);
            this.hits = this.baseDamage > 0 ? Math.max(1, hits) : 0;
            this.nextCycle = nextCycle;
            this.source = source;
            this.estimated = estimated;
            this.certain = certain;
            this.moveName = moveName;
            this.nextNode = nextNode != null ? nextNode : "ROOT";
        }
    }

    private static final Map<String, AttackProfile> FALLBACK_TABLE = new HashMap<String, AttackProfile>();

    static {
        // Act 1 常规怪（数值核对 _patch/monsters.json）
        put("AcidSlime_L", 11, 12, 2, 1);
        put("AcidSlime_M", 7, 8, 2, 1);
        put("AcidSlime_S", 3, 4, 2, 1);
        put("ApologySlime", 3, 3, 99, 1);
        put("SpikeSlime_L", 16, 18, 2, 1);
        put("SpikeSlime_M", 8, 10, 2, 1);
        put("SpikeSlime_S", 5, 6, 2, 1);
        put("Cultist", 6, 6, 99, 1);
        put("FungiBeast", 6, 6, 99, 1);
        put("JawWorm", 11, 12, 2, 1);
        put("LouseNormal", 6, 7, 2, 1);
        put("LouseDefensive", 6, 7, 2, 1);
        put("Looter", 10, 11, 2, 1);
        put("SlaverBlue", 12, 13, 2, 1);
        put("SlaverRed", 13, 14, 2, 1);
        put("GremlinFat", 4, 5, 2, 1);
        put("GremlinThief", 9, 10, 2, 1);
        put("GremlinTsundere", 6, 8, 2, 1);
        put("GremlinWarrior", 4, 5, 2, 1);
        put("GremlinWizard", 25, 30, 2, 1);

        // Act 2 常规怪 & 精英 & Boss
        put("BanditBear", 18, 20, 2, 1);
        put("BanditLeader", 10, 12, 2, 1);
        put("BanditPointy", 5, 6, 2, 2);
        put("BronzeOrb", 8, 8, 99, 1);
        put("Byrd", 1, 1, 2, 5);
        put("Centurion", 12, 14, 2, 1);
        put("Chosen", 18, 21, 2, 1);
        put("Healer", 8, 9, 2, 1);
        put("Mugger", 10, 11, 2, 1);
        put("ShelledParasite", 18, 21, 2, 1);
        put("SnakePlant", 7, 8, 2, 3);
        put("Snecko", 15, 18, 2, 1);
        put("SphericGuardian", 10, 11, 2, 2);
        put("TorchHead", 7, 7, 99, 1);
        put("Taskmaster", 7, 7, 99, 1);
        put("GremlinLeader", 6, 6, 99, 3);
        put("BookOfStabbing", 6, 7, 3, 2);
        put("Champ", 16, 18, 4, 1);
        put("TheCollector", 18, 21, 4, 1);

        // Act 3 常规怪 & 精英 & Boss
        put("Darkling", 8, 9, 2, 2);
        put("Exploder", 9, 11, 2, 1);
        put("Maw", 25, 30, 2, 1);
        put("OrbWalker", 15, 16, 2, 1);
        put("Repulsor", 11, 13, 2, 1);
        put("Spiker", 7, 9, 2, 1);
        put("SpireGrowth", 16, 18, 2, 1);
        put("WrithingMass", 15, 16, 2, 1);
        put("SnakeDagger", 9, 9, 99, 1);
        put("Reptomancer", 13, 16, 3, 2);
        put("Nemesis", 6, 7, 3, 3);
        put("GiantHead", 30, 40, 3, 1);
        put("Transient", 30, 40, 2, 1);
        put("Donu", 10, 12, 4, 2);
        put("Deca", 10, 12, 4, 2);
        put("AwakenedOne", 20, 20, 99, 1);
        put("TimeEater", 7, 8, 4, 3);

        // Act 4 精英 & 心脏
        put("SpireShield", 12, 14, 3, 1);
        put("SpireSpear", 5, 6, 3, 3);
        put("CorruptHeart", 2, 2, 4, 15);
    }

    private EnemyIntentModel() {
    }

    private static void put(String id, int low, int high, int asc, int hits) {
        FALLBACK_TABLE.put(id, new AttackProfile(low, high, asc, hits));
    }

    static AttackProfile fallbackOf(String enemyId) {
        return enemyId == null ? null : FALLBACK_TABLE.get(enemyId);
    }

    /** 根据实机快照初始化该敌人的循环相位（仅在 Root 状态调用一次）。 */
    static int initialCycle(String enemyId, String intent, int intentBase, int intentHits,
                            int combatTurn, Map<String, Integer> enemyPowers) {
        if (enemyId == null) {
            return 0;
        }
        if ("Lagavulin".equals(enemyId)) {
            if ("SLEEP".equals(intent)) {
                return -1;
            }
            if ("STUN".equals(intent)) {
                return -2;
            }
            if ("STRONG_DEBUFF".equals(intent) || "DEBUFF".equals(intent)) {
                return 2;
            }
            return 0;
        }
        if ("Hexaghost".equals(enemyId)) {
            if (intentBase <= 0 && combatTurn <= 1) {
                return 0; // Activate
            }
            if (intentHits == 6 && combatTurn <= 2) {
                return 1; // Divider
            }
            if (intentHits == 6) {
                return 8; // Inferno
            }
            if (intentBase <= 0) {
                return 5; // Inflame
            }
            if (intentHits == 2) {
                return 3; // Tackle
            }
            return 2; // Sear
        }
        if ("TheGuardian".equals(enemyId)) {
            boolean defensive = enemyPowers != null && enemyPowers.getOrDefault(PowerIds.SHARP_HIDE, 0) > 0;
            if (defensive) {
                return intentHits == 2 ? 11 : 10; // 10=Roll(9/10), 11=TwinSlam(8x2)
            }
            if (intentBase >= 30) {
                return 1; // Fierce Bash
            }
            if (intentHits == 4) {
                return 3; // Whirlwind
            }
            if ("STRONG_DEBUFF".equals(intent) || "DEBUFF".equals(intent)) {
                return 2; // Vent Steam
            }
            return 0; // Charging Up
        }
        if ("SlimeBoss".equals(enemyId)) {
            if (intentBase >= 30) {
                return 2; // Slam (35/38)
            }
            if ("STRONG_DEBUFF".equals(intent) || "DEBUFF".equals(intent)) {
                return 0; // Goop Spray
            }
            return 1; // Preparing
        }
        if ("BronzeAutomaton".equals(enemyId)) {
            if (intentBase >= 40) {
                return 5; // HYPER BEAM
            }
            if ("STUN".equals(intent)) {
                return 6; // Stunned
            }
            if (intentHits == 2) {
                return 1; // Flail
            }
            if ("DEFEND_BUFF".equals(intent) || "BUFF".equals(intent)) {
                return 2; // Boost
            }
            return 0; // Spawn Orbs
        }
        if ("BookOfStabbing".equals(enemyId)) {
            // 记录当前多段刺击段数（初始至少 2 段，每轮多段刺击 +1）
            return intentHits >= 2 ? intentHits : 2;
        }
        if ("GiantHead".equals(enemyId)) {
            if (intentBase >= 30) {
                return intentBase; // 已进入 It Is Time，直接存当前基础伤害（每回合 +5）
            }
            // 倒计时剩余回合（负数表示还剩几回合进入 It Is Time）
            return -Math.max(1, 5 - combatTurn);
        }
        if ("Nemesis".equals(enemyId)) {
            boolean intang = enemyPowers != null && enemyPowers.getOrDefault(PowerIds.INTANGIBLE, 0) > 0;
            return intang ? 1 : 0; // 0/1 交替无实体
        }
        if ("Donu".equals(enemyId)) {
            return intentBase <= 0 ? 0 : 1; // 0=CircleOfPower(+3Str), 1=Beam
        }
        if ("Deca".equals(enemyId)) {
            return intentBase > 0 ? 0 : 1; // 0=Beam(+2Dazed), 1=SquareOfProtection
        }
        if ("Transient".equals(enemyId)) {
            return intentBase > 0 ? intentBase : 30;
        }
        if ("SnakeDagger".equals(enemyId)) {
            return intentBase >= 20 ? 1 : 0; // 0=Wound(9), 1=Explode(25)
        }
        if ("Exploder".equals(enemyId)) {
            return Math.min(2, Math.max(0, combatTurn - 1)); // 0,1=Slam, 2=Explode(30)
        }
        if ("GremlinWizard".equals(enemyId)) {
            return intentBase >= 20 ? 2 : Math.min(1, Math.max(0, combatTurn - 1));
        }
        if ("CorruptHeart".equals(enemyId)) {
            if (combatTurn <= 1 && intentBase <= 0) {
                return 0; // Debilitate
            }
            if (intentBase <= 0) {
                return 3; // Buff
            }
            return intentHits >= 10 ? 1 : 2; // 1=BloodShots, 2=Echo
        }
        return 0;
    }

    /** 结算当前敌人本回合行动产生的非攻击/附带效果（加力量/加格挡/塞状态牌/给玩家上负面）。 */
    static TurnEffect resolveCurrentTurnEffect(String enemyId, int cycle, int baseDmg, int hits,
                                               int hpNow, int hpAtTurnStart, int combatTurn,
                                               int asc, Map<String, Integer> enemyPowers) {
        TurnEffect fx = new TurnEffect();
        if (enemyId == null) {
            return fx;
        }
        if ("GremlinNob".equals(enemyId)) {
            if (baseDmg <= 0 && enemyPowers.getOrDefault(PowerIds.ENRAGE, 0) <= 0) {
                fx.enemyEnrageGain = asc >= 18 ? 3 : 2;
            } else if (baseDmg == 6 || baseDmg == 8) {
                fx.playerVuln = 2;
            }
        } else if ("Cultist".equals(enemyId)) {
            if (baseDmg <= 0 && enemyPowers.getOrDefault(PowerIds.RITUAL, 0) <= 0) {
                fx.enemyRitualGain = asc >= 17 ? 5 : (asc >= 2 ? 4 : 3);
            }
        } else if ("Sentry".equals(enemyId)) {
            if (baseDmg <= 0) {
                fx.addDazed = asc >= 18 ? 3 : 2;
            }
        } else if ("Lagavulin".equals(enemyId)) {
            if (cycle == -1 && (hpNow < hpAtTurnStart || combatTurn >= 3)) {
                fx.clearEnemyMetallicize = true;
            } else if (cycle == 2 && baseDmg <= 0) {
                int drain = asc >= 18 ? 2 : 1;
                fx.playerStrDelta = -drain;
                fx.playerDexDelta = -drain;
            }
        } else if ("Hexaghost".equals(enemyId)) {
            if (cycle == 2 || cycle == 4 || cycle == 7) {
                fx.addBurn = asc >= 19 ? 2 : 1;
            } else if (cycle == 5) {
                fx.enemyBlockGain = 12;
                fx.enemyStrengthGain = asc >= 19 ? 3 : 2;
            } else if (cycle == 8) {
                fx.addBurn = 3;
            }
        } else if ("TheGuardian".equals(enemyId)) {
            if (cycle == 0) {
                fx.enemyBlockGain = 9;
            } else if (cycle == 2) {
                fx.playerWeak = 2;
                fx.playerVuln = 2;
            }
        } else if ("SlimeBoss".equals(enemyId)) {
            if (cycle == 0 && baseDmg <= 0) {
                fx.addSlimed = asc >= 19 ? 5 : 3;
            }
        } else if ("JawWorm".equals(enemyId)) {
            // 实机 STS1 中大颚虫第 1 回合固定撕咬（Chomp），第 2 回合起才可能咆哮（Bellow）
            if (baseDmg <= 0 && combatTurn >= 2) {
                fx.enemyStrengthGain = asc >= 17 ? 5 : (asc >= 2 ? 4 : 3);
                fx.enemyBlockGain = asc >= 17 ? 9 : 6;
            } else if (baseDmg == 7) {
                fx.enemyBlockGain = 5;
            }
        } else if ("FungiBeast".equals(enemyId) && baseDmg <= 0) {
            fx.enemyStrengthGain = asc >= 17 ? 5 : (asc >= 2 ? 4 : 3);
        } else if ("LouseNormal".equals(enemyId) && baseDmg <= 0) {
            fx.enemyStrengthGain = asc >= 17 ? 4 : 3;
        } else if ("LouseDefensive".equals(enemyId) && baseDmg <= 0) {
            fx.playerWeak = 2;
        } else if ("Taskmaster".equals(enemyId)) {
            fx.addWound = asc >= 18 ? 3 : (asc >= 3 ? 2 : 1);
            if (asc >= 18) {
                fx.enemyStrengthGain = 1;
            }
        } else if ("BronzeAutomaton".equals(enemyId)) {
            if (cycle == 2 || cycle == 4) {
                fx.enemyBlockGain = asc >= 9 ? 12 : 9;
                fx.enemyStrengthGain = asc >= 4 ? 4 : 3;
            }
        } else if ("GremlinLeader".equals(enemyId) && baseDmg <= 0) {
            fx.enemyStrengthGain = asc >= 18 ? 5 : (asc >= 3 ? 4 : 3);
            fx.enemyBlockGain = asc >= 18 ? 10 : 6;
        } else if ("Champ".equals(enemyId) && baseDmg <= 0) {
            fx.enemyStrengthGain = asc >= 19 ? 4 : 2;
        } else if ("TheCollector".equals(enemyId) && baseDmg <= 0) {
            fx.enemyStrengthGain = asc >= 19 ? 5 : 3;
            fx.enemyBlockGain = asc >= 9 ? 18 : 15;
        } else if ("Donu".equals(enemyId) && baseDmg <= 0) {
            fx.enemyStrengthGain = 3;
        } else if ("Deca".equals(enemyId)) {
            if (baseDmg > 0) {
                fx.addDazed = 2;
            } else {
                fx.enemyBlockGain = 16;
                if (asc >= 19) {
                    fx.enemyPlatedGain = 3;
                }
            }
        } else if ("Nemesis".equals(enemyId)) {
            if (baseDmg <= 0) {
                fx.addBurn = asc >= 18 ? 5 : 3;
            }
        } else if ("SnakeDagger".equals(enemyId) && cycle == 0) {
            fx.addWound = 1;
        } else if ("Spiker".equals(enemyId) && baseDmg <= 0) {
            fx.enemyThornsGain = 2;
        } else if ("SpireGrowth".equals(enemyId) && baseDmg <= 0) {
            fx.playerConstricted = asc >= 17 ? 12 : 10;
        } else if ("OrbWalker".equals(enemyId) && baseDmg > 0 && baseDmg <= 11) {
            fx.addBurn = 1;
        } else if ("Repulsor".equals(enemyId) && baseDmg <= 0) {
            fx.addDazed = 2;
        } else if ("AcidSlime_L".equals(enemyId) && baseDmg > 0 && baseDmg <= 12) {
            fx.addSlimed = 2;
        } else if ("SpikeSlime_L".equals(enemyId) && baseDmg > 0) {
            fx.addSlimed = 2;
        } else if ("CorruptHeart".equals(enemyId)) {
            if (cycle == 0) {
                fx.playerVuln = 2;
                fx.playerWeak = 2;
                fx.playerFrail = 2;
                fx.addDazed = 1;
                fx.addWound = 1;
                fx.addBurn = 1;
                fx.addSlimed = 1;
            } else if (cycle == 3) {
                fx.enemyStrengthGain = 2;
            }
        }
        return fx;
    }

    /** 预测该敌人的下一回合意图与新相位。 */
    static NextMove predictNextMove(String enemyId, int cycle, int curBase, int curHits,
                                    int hpNow, int hpAtTurnStart, int combatTurn,
                                    int playerHp, int asc) {
        if ("GremlinNob".equals(enemyId)) {
            if (curBase <= 0) {
                return new NextMove(asc >= 3 ? 8 : 6, 1, 1, "nob_skullbash", true);
            }
            if (curBase == 6 || curBase == 8) {
                return new NextMove(asc >= 3 ? 16 : 14, 1, 2, "nob_rush", true);
            }
            return new NextMove(curBase, curHits, 2, "nob_carry", false);
        }
        if ("Sentry".equals(enemyId)) {
            if (curBase <= 0) {
                return new NextMove(asc >= 3 ? 10 : 9, 1, 1, "sentry_beam", true);
            }
            return new NextMove(0, 0, 0, "sentry_bolt", true);
        }
        if ("Cultist".equals(enemyId) && curBase <= 0) {
            return new NextMove(6, 1, 1, "cultist_strike", true);
        }
        if ("Lagavulin".equals(enemyId)) {
            int atk = asc >= 3 ? 20 : 18;
            if (cycle == -1) {
                if (hpNow < hpAtTurnStart || combatTurn >= 3) {
                    return new NextMove(atk, 1, 0, "lagavulin_wake", true);
                }
                return new NextMove(0, 0, -1, "lagavulin_sleep", true);
            }
            if (cycle == -2 || cycle == 2) {
                return new NextMove(atk, 1, 0, "lagavulin_atk1", true);
            }
            if (cycle == 0) {
                return new NextMove(atk, 1, 1, "lagavulin_atk2", true);
            }
            return new NextMove(0, 0, 2, "lagavulin_siphon", true);
        }
        if ("Hexaghost".equals(enemyId)) {
            int tackle = asc >= 4 ? 6 : 5;
            int inferno = asc >= 4 ? 3 : 2;
            if (cycle == 0) {
                return new NextMove(Math.max(1, playerHp / 12 + 1), 6, 1, "hexa_divider", true);
            }
            if (cycle == 1 || cycle == 8) {
                return new NextMove(6, 1, 2, "hexa_sear1", true);
            }
            if (cycle == 2) {
                return new NextMove(tackle, 2, 3, "hexa_tackle1", true);
            }
            if (cycle == 3) {
                return new NextMove(6, 1, 4, "hexa_sear2", true);
            }
            if (cycle == 4) {
                return new NextMove(0, 0, 5, "hexa_inflame", true);
            }
            if (cycle == 5) {
                return new NextMove(tackle, 2, 6, "hexa_tackle2", true);
            }
            if (cycle == 6) {
                return new NextMove(6, 1, 7, "hexa_sear3", true);
            }
            return new NextMove(inferno, 6, 8, "hexa_inferno", true);
        }
        if ("TheGuardian".equals(enemyId)) {
            if (cycle == 0) {
                return new NextMove(asc >= 4 ? 36 : 32, 1, 1, "guardian_bash", true);
            }
            if (cycle == 1) {
                return new NextMove(0, 0, 2, "guardian_vent", true);
            }
            if (cycle == 2) {
                return new NextMove(5, 4, 3, "guardian_whirl", true);
            }
            if (cycle == 3) {
                return new NextMove(0, 0, 0, "guardian_charge", true);
            }
            if (cycle == 10) {
                return new NextMove(8, 2, 11, "guardian_twinslam", true);
            }
            return new NextMove(5, 4, 3, "guardian_whirl", true);
        }
        if ("SlimeBoss".equals(enemyId)) {
            if (cycle == 0) {
                return new NextMove(0, 0, 1, "slimeboss_prep", true);
            }
            if (cycle == 1) {
                return new NextMove(asc >= 4 ? 38 : 35, 1, 2, "slimeboss_slam", true);
            }
            return new NextMove(0, 0, 0, "slimeboss_goop", true);
        }
        if ("GremlinWizard".equals(enemyId)) {
            if (cycle < 1) {
                return new NextMove(0, 0, cycle + 1, "wizard_charge", true);
            }
            return new NextMove(asc >= 2 ? 30 : 25, 1, 2, "wizard_blast", true);
        }
        if ("BookOfStabbing".equals(enemyId)) {
            int nextHits = Math.max(2, cycle + 1);
            return new NextMove(asc >= 3 ? 7 : 6, nextHits, nextHits, "stab_escalate", true);
        }
        if ("BronzeAutomaton".equals(enemyId)) {
            int flail = asc >= 4 ? 8 : 7;
            int beam = asc >= 4 ? 50 : 45;
            if (cycle == 0 || cycle == 2 || cycle == 6) {
                int nc = (cycle == 2) ? 3 : 1;
                return new NextMove(flail, 2, nc, "auto_flail", true);
            }
            if (cycle == 1 || cycle == 3) {
                return new NextMove(0, 0, cycle + 1, "auto_boost", true);
            }
            if (cycle == 4) {
                return new NextMove(beam, 1, 5, "auto_hyperbeam", true);
            }
            return new NextMove(0, 0, 6, "auto_stun", true);
        }
        if ("GiantHead".equals(enemyId)) {
            if (cycle < -1) {
                return new NextMove(13, 1, cycle + 1, "head_count", true);
            }
            if (cycle == -1) {
                int start = asc >= 3 ? 40 : 30;
                return new NextMove(start, 1, start, "head_time", true);
            }
            int cap = asc >= 3 ? 70 : 60;
            int nextDmg = Math.min(cap, Math.max(30, cycle) + 5);
            return new NextMove(nextDmg, 1, nextDmg, "head_escalate", true);
        }
        if ("Nemesis".equals(enemyId)) {
            int nextCyc = cycle == 0 ? 1 : 0;
            return new NextMove(asc >= 3 ? 7 : 6, 3, nextCyc, "nemesis_atk", true);
        }
        if ("Donu".equals(enemyId)) {
            if (cycle == 0) {
                return new NextMove(asc >= 4 ? 12 : 10, 2, 1, "donu_beam", true);
            }
            return new NextMove(0, 0, 0, "donu_circle", true);
        }
        if ("Deca".equals(enemyId)) {
            if (cycle == 0) {
                return new NextMove(0, 0, 1, "deca_square", true);
            }
            return new NextMove(asc >= 4 ? 12 : 10, 2, 0, "deca_beam", true);
        }
        if ("Transient".equals(enemyId)) {
            int nextDmg = Math.max(30, cycle) + 10;
            return new NextMove(nextDmg, 1, nextDmg, "transient_escalate", true);
        }
        if ("SnakeDagger".equals(enemyId)) {
            if (cycle == 0) {
                return new NextMove(25, 1, 1, "dagger_explode", true);
            }
            return new NextMove(0, 0, 1, "dagger_dead", true);
        }
        if ("Exploder".equals(enemyId)) {
            if (cycle < 1) {
                return new NextMove(asc >= 2 ? 11 : 9, 1, cycle + 1, "exploder_slam", true);
            }
            return new NextMove(30, 1, 2, "exploder_boom", true);
        }
        if ("CorruptHeart".equals(enemyId)) {
            int multiHits = asc >= 4 ? 15 : 12;
            int echo = asc >= 4 ? 45 : 40;
            if (cycle == 0 || cycle == 3) {
                return new NextMove(2, multiHits, 1, "heart_bloodshots", true);
            }
            if (cycle == 1) {
                return new NextMove(echo, 1, 2, "heart_echo", true);
            }
            return new NextMove(0, 0, 3, "heart_buff", true);
        }

        // 其余怪物：攻击回合沿用 carry；非攻击回合优先查观测表，否则查 monsters.json 精准攻击剖面
        if (curBase > 0 && curHits > 0) {
            return new NextMove(curBase, curHits, cycle, "carry", false);
        }
        Snapshot.ObservedAttack observed = Snapshot.observedAttackDetail(enemyId);
        if (observed != null && observed.baseDamage > 0) {
            return new NextMove(observed.baseDamage, observed.hits, cycle, "observed", true);
        }
        AttackProfile profile = fallbackOf(enemyId);
        if (profile != null) {
            return new NextMove(profile.baseFor(asc), profile.hits, cycle, "monsters_json", true);
        }
        return new NextMove(0, 0, cycle, "unknown_no_history", true);
    }

    /**
     * P3/P5/P7 统一入口：优先用 MonsterIntentSim（Move Graph + 克隆 aiRng）确定性重放；
     * 无图或无 RNG 或图含 unknown 时自动回退手写表并显式标注 src=table-est|unknown, certain=false；
     * 若图含未建模 externalDependsOn 则仍返回精确图招式，但 certain=false。
     */
    static NextMove predictNextMoveWithGraph(String enemyId,
                                             String currentNode,
                                             String lastMove,
                                             String prevMove,
                                             int baseAttack0,
                                             int cycle,
                                             int curBase,
                                             int curHits,
                                             int hp,
                                             int maxHp,
                                             int combatTurn,
                                             int playerHp,
                                             int asc,
                                             AiRngState.Cursor rngCursor) {
        return predictNextMoveWithGraph(enemyId, currentNode, false, lastMove, prevMove, baseAttack0,
                cycle, curBase, curHits, hp, maxHp, 0, Math.max(0, maxHp - hp),
                combatTurn, playerHp, asc, rngCursor);
    }

    static NextMove predictNextMoveWithGraph(String enemyId,
                                             String currentNode,
                                             boolean firstMove,
                                             String lastMove,
                                             String prevMove,
                                             int baseAttack0,
                                             int cycle,
                                             int curBase,
                                             int curHits,
                                             int hp,
                                             int maxHp,
                                             int aliveAllies,
                                             int teamMissingHp,
                                             int combatTurn,
                                             int playerHp,
                                             int asc,
                                             AiRngState.Cursor rngCursor) {
        int stabCnt = "BookOfStabbing".equals(enemyId) ? Math.max(1, cycle) : 1;
        MonsterAiGraph.WalkContext wCtx = new MonsterAiGraph.WalkContext(
                hp, maxHp, aliveAllies, teamMissingHp, stabCnt, true, true);
        boolean effFirst = firstMove || MonsterIntentSim.isTrulyFirstMove(lastMove, prevMove, combatTurn, curBase, curHits);
        MonsterIntentSim.StepOutcome step = MonsterIntentSim.stepEnemyByGraph(
                enemyId, currentNode, effFirst, lastMove, prevMove, asc, baseAttack0, wCtx, rngCursor);
        if (step != null) {
            int nextCyc = "BookOfStabbing".equals(enemyId) ? step.nextStabCount : cycle;
            return new NextMove(step.baseDamage, step.hits, nextCyc, step.src,
                    !step.certain, step.certain, step.moveName, step.nextNode);
        }
        NextMove fallback = predictNextMove(enemyId, cycle, curBase, curHits, hp, maxHp, combatTurn, playerHp, asc);
        String normSrc = "unknown_no_history".equals(fallback.source) ? "unknown" : "table-est";
        return new NextMove(fallback.baseDamage, fallback.hits, fallback.nextCycle, normSrc,
                fallback.estimated, false, null, "ROOT");
    }

    /** 已收录全怪物剖面数量（用于启动自检）。 */
    static int coveredMonsterCount() {
        return FALLBACK_TABLE.size();
    }
}