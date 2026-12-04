package combatsolver.sts1;

import java.util.HashMap;
import java.util.Map;

/**
 * 静默猎手（Silent）、故障机器人（Defect）、观者（Watcher）及临时衍生牌效果注册表。
 *
 * 所有 cardID、费用、伤害、格挡、升级增量均由 desktop-1.0.jar 字节码提取核对；
 * 含随机发现/随机选牌交互的牌（如 Venomology/Distraction/Chaos/Creative AI/Hello World/
 * White Noise/ForeignInfluence/Omniscience/Wish 等）按“宁可少算不可错算”原则留白不登记。
 */
final class ClassCardRegistries {

    static final int SILENT_TOTAL_CARDS = 75;
    static final int DEFECT_TOTAL_CARDS = 76;
    static final int WATCHER_TOTAL_CARDS = 77;

    static final Map<String, CardEffects.Effect> SILENT_BASE = new HashMap<String, CardEffects.Effect>();
    static final Map<String, CardEffects.Effect> SILENT_UPG = new HashMap<String, CardEffects.Effect>();

    static final Map<String, CardEffects.Effect> DEFECT_BASE = new HashMap<String, CardEffects.Effect>();
    static final Map<String, CardEffects.Effect> DEFECT_UPG = new HashMap<String, CardEffects.Effect>();

    static final Map<String, CardEffects.Effect> WATCHER_BASE = new HashMap<String, CardEffects.Effect>();
    static final Map<String, CardEffects.Effect> WATCHER_UPG = new HashMap<String, CardEffects.Effect>();

    static final Map<String, CardEffects.Effect> TEMP_BASE = new HashMap<String, CardEffects.Effect>();
    static final Map<String, CardEffects.Effect> TEMP_UPG = new HashMap<String, CardEffects.Effect>();

    private static CardEffects.Builder b() { return CardEffects.b(); }
    private static void regS(String id, CardEffects.Effect base, CardEffects.Effect upg) { SILENT_BASE.put(id, base); SILENT_UPG.put(id, upg); }
    private static void regD(String id, CardEffects.Effect base, CardEffects.Effect upg) { DEFECT_BASE.put(id, base); DEFECT_UPG.put(id, upg); }
    private static void regW(String id, CardEffects.Effect base, CardEffects.Effect upg) { WATCHER_BASE.put(id, base); WATCHER_UPG.put(id, upg); }
    private static void regT(String id, CardEffects.Effect base, CardEffects.Effect upg) { TEMP_BASE.put(id, base); TEMP_UPG.put(id, upg); }

    static {
        initSilent();
        initDefect();
        initWatcher();
        initTemp();
    }

    private static void initSilent() {
        regS("Strike_G", b().cost(1).dmg(6).flag("attack", 1).build(), b().cost(1).dmg(9).flag("attack", 1).build());
        regS("Defend_G", b().cost(1).blk(5).skill().build(), b().cost(1).blk(8).skill().build());
        regS("Neutralize", b().cost(0).dmg(3).weak(1).flag("attack", 1).build(), b().cost(0).dmg(4).weak(2).flag("attack", 1).build());
        regS("Survivor", b().cost(1).blk(8).skill().flag("discard", 1).build(), b().cost(1).blk(11).skill().flag("discard", 1).build());

        regS("A Thousand Cuts", b().cost(2).exhaust().power(PowerIds.THOUSAND_CUTS, 1).build(), b().cost(2).exhaust().power(PowerIds.THOUSAND_CUTS, 2).build());
        regS("Accuracy", b().cost(1).exhaust().power(PowerIds.ACCURACY, 4).build(), b().cost(1).exhaust().power(PowerIds.ACCURACY, 6).build());
        regS("After Image", b().cost(1).exhaust().power(PowerIds.AFTER_IMAGE, 1).build(), b().cost(1).exhaust().power(PowerIds.AFTER_IMAGE, 1).build());
        regS("Caltrops", b().cost(1).exhaust().power(PowerIds.THORNS, 3).build(), b().cost(1).exhaust().power(PowerIds.THORNS, 5).build());
        regS("Envenom", b().cost(2).exhaust().power(PowerIds.ENVENOM, 1).build(), b().cost(1).exhaust().power(PowerIds.ENVENOM, 1).build());
        regS("Footwork", b().cost(1).exhaust().power(PowerIds.DEXTERITY, 2).build(), b().cost(1).exhaust().power(PowerIds.DEXTERITY, 3).build());
        regS("Infinite Blades", b().cost(1).exhaust().power(PowerIds.INFINITE_BLADES, 1).build(), b().cost(1).exhaust().power(PowerIds.INFINITE_BLADES, 1).build());
        regS("Noxious Fumes", b().cost(1).exhaust().power(PowerIds.NOXIOUS_FUMES, 2).build(), b().cost(1).exhaust().power(PowerIds.NOXIOUS_FUMES, 3).build());
        regS("Wraith Form v2", b().cost(3).exhaust().power(PowerIds.INTANGIBLE_PLAYER, 2).power(PowerIds.WRAITH_FORM, 1).build(),
                b().cost(3).exhaust().power(PowerIds.INTANGIBLE_PLAYER, 3).power(PowerIds.WRAITH_FORM, 1).build());

        regS("Blade Dance", b().cost(1).skill().flag("addShivs", 3).build(), b().cost(1).skill().flag("addShivs", 4).build());
        regS("Cloak And Dagger", b().cost(1).blk(6).skill().flag("addShivs", 1).build(), b().cost(1).blk(6).skill().flag("addShivs", 2).build());
        regS("Storm of Steel", b().cost(1).skill().flag("stormOfSteel", 1).build(), b().cost(1).skill().flag("stormOfSteel", 2).build());
        regS("Acrobatics", b().cost(1).draw(3).skill().flag("discard", 1).build(), b().cost(1).draw(4).skill().flag("discard", 1).build());
        regS("Adrenaline", b().cost(0).energy(1).draw(2).skill().exhaust().build(), b().cost(0).energy(2).draw(2).skill().exhaust().build());
        regS("All Out Attack", b().cost(1).dmg(10).all().flag("attack", 1).flag("discard", 1).build(), b().cost(1).dmg(14).all().flag("attack", 1).flag("discard", 1).build());
        regS("Backflip", b().cost(1).blk(5).draw(2).skill().build(), b().cost(1).blk(8).draw(2).skill().build());
        regS("Backstab", b().cost(0).dmg(11).flag("attack", 1).exhaust().build(), b().cost(0).dmg(15).flag("attack", 1).exhaust().build());
        regS("Bane", b().cost(1).dmg(7).flag("attack", 1).flag("bane", 1).build(), b().cost(1).dmg(10).flag("attack", 1).flag("bane", 1).build());
        regS("Blur", b().cost(1).blk(5).skill().flag("blur", 1).build(), b().cost(1).blk(8).skill().flag("blur", 1).build());
        regS("Bouncing Flask", b().cost(2).poison(9).skill().all().approximate().build(), b().cost(2).poison(12).skill().all().approximate().build());
        regS("Bullet Time", b().cost(3).skill().flag("bulletTime", 1).build(), b().cost(2).skill().flag("bulletTime", 1).build());
        regS("Burst", b().cost(1).skill().flag("burst", 1).build(), b().cost(1).skill().flag("burst", 2).build());
        regS("Catalyst", b().cost(1).skill().exhaust().flag("catalyst", 2).build(), b().cost(1).skill().exhaust().flag("catalyst", 3).build());
        regS("Choke", b().cost(2).dmg(12).flag("attack", 1).flag("choke", 3).build(), b().cost(2).dmg(12).flag("attack", 1).flag("choke", 5).build());
        regS("Concentrate", b().cost(0).energy(2).skill().flag("discard", 3).build(), b().cost(0).energy(2).skill().flag("discard", 2).build());
        regS("Corpse Explosion", b().cost(2).poison(6).skill().flag("corpseExplosion", 1).build(), b().cost(2).poison(9).skill().flag("corpseExplosion", 1).build());
        regS("Crippling Poison", b().cost(2).poison(4).weak(2).skill().all().exhaust().build(), b().cost(2).poison(7).weak(2).skill().all().exhaust().build());
        regS("Dagger Spray", b().cost(1).dmg(4).hits(2).all().flag("attack", 1).build(), b().cost(1).dmg(6).hits(2).all().flag("attack", 1).build());
        regS("Dagger Throw", b().cost(1).dmg(9).draw(1).flag("attack", 1).flag("discard", 1).build(), b().cost(1).dmg(12).draw(1).flag("attack", 1).flag("discard", 1).build());
        regS("Dash", b().cost(2).dmg(10).blk(10).flag("attack", 1).build(), b().cost(2).dmg(13).blk(13).flag("attack", 1).build());
        regS("Deadly Poison", b().cost(1).poison(5).skill().build(), b().cost(1).poison(7).skill().build());
        regS("Deflect", b().cost(0).blk(4).skill().build(), b().cost(0).blk(7).skill().build());
        regS("Die Die Die", b().cost(1).dmg(13).all().flag("attack", 1).exhaust().build(), b().cost(1).dmg(17).all().flag("attack", 1).exhaust().build());
        regS("Dodge and Roll", b().cost(1).blk(4).skill().flag("nextTurnBlock", 4).build(), b().cost(1).blk(6).skill().flag("nextTurnBlock", 6).build());
        regS("Doppelganger", b().xCost().skill().exhaust().flag("doppelganger", 1).build(), b().xCost().skill().exhaust().flag("doppelganger", 2).build());
        regS("Endless Agony", b().cost(0).dmg(4).flag("attack", 1).exhaust().build(), b().cost(0).dmg(6).flag("attack", 1).exhaust().build());
        regS("Escape Plan", b().cost(0).draw(1).blk(3).skill().approximate().build(), b().cost(0).draw(1).blk(5).skill().approximate().build());
        regS("Eviscerate", b().cost(3).dmg(7).hits(3).flag("attack", 1).build(), b().cost(3).dmg(9).hits(3).flag("attack", 1).build());
        regS("Finisher", b().cost(1).dmg(6).flag("attack", 1).flag("finisher", 1).build(), b().cost(1).dmg(8).flag("attack", 1).flag("finisher", 1).build());
        regS("Flechettes", b().cost(1).dmg(4).flag("attack", 1).flag("flechettes", 1).build(), b().cost(1).dmg(6).flag("attack", 1).flag("flechettes", 1).build());
        regS("Flying Knee", b().cost(1).dmg(8).flag("attack", 1).flag("nextTurnEnergy", 1).build(), b().cost(1).dmg(11).flag("attack", 1).flag("nextTurnEnergy", 1).build());
        regS("Glass Knife", b().cost(1).dmg(8).hits(2).flag("attack", 1).build(), b().cost(1).dmg(12).hits(2).flag("attack", 1).build());
        regS("Grand Finale", b().cost(0).dmg(50).all().flag("attack", 1).flag("grandFinale", 1).build(), b().cost(0).dmg(60).all().flag("attack", 1).flag("grandFinale", 1).build());
        regS("Heel Hook", b().cost(1).dmg(5).flag("attack", 1).flag("heelHook", 1).build(), b().cost(1).dmg(8).flag("attack", 1).flag("heelHook", 1).build());
        regS("Leg Sweep", b().cost(2).blk(11).weak(2).skill().build(), b().cost(2).blk(14).weak(3).skill().build());
        regS("Malaise", b().xCost().skill().exhaust().flag("malaise", 1).build(), b().xCost().skill().exhaust().flag("malaise", 2).build());
        regS("Masterful Stab", b().cost(0).dmg(12).flag("attack", 1).build(), b().cost(0).dmg(16).flag("attack", 1).build());
        regS("Outmaneuver", b().cost(1).skill().flag("nextTurnEnergy", 2).build(), b().cost(1).skill().flag("nextTurnEnergy", 3).build());
        regS("Phantasmal Killer", b().cost(1).skill().flag("phantasmal", 1).build(), b().cost(0).skill().flag("phantasmal", 1).build());
        regS("PiercingWail", b().cost(1).skill().all().exhaust().flag("piercingWail", 6).build(), b().cost(1).skill().all().exhaust().flag("piercingWail", 8).build());
        regS("Poisoned Stab", b().cost(1).dmg(6).poison(3).flag("attack", 1).build(), b().cost(1).dmg(8).poison(4).flag("attack", 1).build());
        regS("Predator", b().cost(2).dmg(15).flag("attack", 1).flag("nextTurnDraw", 2).build(), b().cost(2).dmg(20).flag("attack", 1).flag("nextTurnDraw", 2).build());
        regS("Prepared", b().cost(0).draw(1).skill().flag("discard", 1).build(), b().cost(0).draw(2).skill().flag("discard", 2).build());
        regS("Quick Slash", b().cost(1).dmg(8).draw(1).flag("attack", 1).build(), b().cost(1).dmg(12).draw(1).flag("attack", 1).build());
        regS("Riddle With Holes", b().cost(2).dmg(3).hits(5).flag("attack", 1).build(), b().cost(2).dmg(4).hits(5).flag("attack", 1).build());
        regS("Skewer", b().xCost().dmg(7).flag("attack", 1).build(), b().xCost().dmg(10).flag("attack", 1).build());
        regS("Slice", b().cost(0).dmg(6).flag("attack", 1).build(), b().cost(0).dmg(9).flag("attack", 1).build());
        regS("Underhanded Strike", b().cost(2).dmg(12).flag("attack", 1).flag("sneakyStrike", 1).build(), b().cost(2).dmg(16).flag("attack", 1).flag("sneakyStrike", 1).build());
        regS("Sucker Punch", b().cost(1).dmg(7).weak(1).flag("attack", 1).build(), b().cost(1).dmg(9).weak(2).flag("attack", 1).build());
        regS("Terror", b().cost(1).vuln(99).skill().exhaust().build(), b().cost(0).vuln(99).skill().exhaust().build());
        regS("Unload", b().cost(1).dmg(14).flag("attack", 1).flag("unload", 1).build(), b().cost(1).dmg(18).flag("attack", 1).flag("unload", 1).build());
    }

    private static void initDefect() {
        regD("Strike_B", b().cost(1).dmg(6).flag("attack", 1).build(), b().cost(1).dmg(9).flag("attack", 1).build());
        regD("Defend_B", b().cost(1).blk(5).skill().build(), b().cost(1).blk(8).skill().build());
        regD("Zap", b().cost(1).skill().flag("channelL", 1).build(), b().cost(0).skill().flag("channelL", 1).build());
        regD("Dualcast", b().cost(1).skill().flag("evoke", 2).build(), b().cost(0).skill().flag("evoke", 2).build());

        regD("Biased Cognition", b().cost(1).exhaust().flag("focus", 4).power(PowerIds.BIAS, 1).build(),
                b().cost(1).exhaust().flag("focus", 5).power(PowerIds.BIAS, 1).build());
        regD("Buffer", b().cost(2).exhaust().power(PowerIds.BUFFER, 1).build(), b().cost(2).exhaust().power(PowerIds.BUFFER, 2).build());
        regD("Capacitor", b().cost(1).exhaust().flag("orbSlots", 2).build(), b().cost(1).exhaust().flag("orbSlots", 3).build());
        regD("Defragment", b().cost(1).exhaust().flag("focus", 1).build(), b().cost(1).exhaust().flag("focus", 2).build());
        regD("Echo Form", b().cost(3).exhaust().ethereal().power(PowerIds.ECHO_FORM, 1).build(),
                b().cost(3).exhaust().power(PowerIds.ECHO_FORM, 1).build());
        regD("Electrodynamics", b().cost(2).exhaust().power(PowerIds.ELECTRO, 1).flag("channelL", 2).build(),
                b().cost(2).exhaust().power(PowerIds.ELECTRO, 1).flag("channelL", 3).build());
        regD("Heatsinks", b().cost(1).exhaust().power(PowerIds.HEATSINK, 1).build(), b().cost(1).exhaust().power(PowerIds.HEATSINK, 2).build());
        regD("Loop", b().cost(1).exhaust().power(PowerIds.LOOP, 1).build(), b().cost(1).exhaust().power(PowerIds.LOOP, 2).build());
        regD("Machine Learning", b().cost(1).exhaust().power(PowerIds.DRAW_CARD_NEXT_TURN, 1).approximate().build(),
                b().cost(1).exhaust().power(PowerIds.DRAW_CARD_NEXT_TURN, 1).approximate().build());
        regD("Self Repair", b().cost(1).exhaust().power(PowerIds.REPAIR, 7).build(), b().cost(1).exhaust().power(PowerIds.REPAIR, 10).build());
        regD("Static Discharge", b().cost(1).exhaust().power(PowerIds.STATIC_DISCHARGE, 1).build(), b().cost(1).exhaust().power(PowerIds.STATIC_DISCHARGE, 2).build());
        regD("Storm", b().cost(1).exhaust().power(PowerIds.STORM, 1).build(), b().cost(1).exhaust().power(PowerIds.STORM, 1).build());

        regD("Aggregate", b().cost(1).skill().flag("aggregate", 4).build(), b().cost(1).skill().flag("aggregate", 3).build());
        regD("All For One", b().cost(2).dmg(10).flag("attack", 1).approximate().build(), b().cost(2).dmg(14).flag("attack", 1).approximate().build());
        regD("Amplify", b().cost(1).skill().flag("amplify", 1).build(), b().cost(1).skill().flag("amplify", 2).build());
        regD("Auto Shields", b().cost(1).blk(11).skill().flag("autoShields", 1).build(), b().cost(1).blk(15).skill().flag("autoShields", 1).build());
        regD("Ball Lightning", b().cost(1).dmg(7).flag("attack", 1).flag("channelL", 1).build(), b().cost(1).dmg(10).flag("attack", 1).flag("channelL", 1).build());
        regD("Barrage", b().cost(1).dmg(4).flag("attack", 1).flag("barrage", 1).build(), b().cost(1).dmg(6).flag("attack", 1).flag("barrage", 1).build());
        regD("Beam Cell", b().cost(0).dmg(3).vuln(1).flag("attack", 1).build(), b().cost(0).dmg(4).vuln(2).flag("attack", 1).build());
        regD("Blizzard", b().cost(1).dmg(0).all().flag("attack", 1).flag("blizzard", 2).build(), b().cost(1).dmg(0).all().flag("attack", 1).flag("blizzard", 3).build());
        regD("BootSequence", b().cost(0).blk(10).skill().exhaust().build(), b().cost(0).blk(13).skill().exhaust().build());
        regD("Chill", b().cost(0).skill().exhaust().flag("chill", 1).build(), b().cost(0).skill().exhaust().flag("chill", 1).build());
        regD("Gash", b().cost(0).dmg(3).flag("attack", 1).flag("claw", 2).build(), b().cost(0).dmg(5).flag("attack", 1).flag("claw", 2).build());
        regD("Cold Snap", b().cost(1).dmg(6).flag("attack", 1).flag("channelF", 1).build(), b().cost(1).dmg(9).flag("attack", 1).flag("channelF", 1).build());
        regD("Compile Driver", b().cost(1).dmg(7).flag("attack", 1).flag("compileDriver", 1).build(), b().cost(1).dmg(10).flag("attack", 1).flag("compileDriver", 1).build());
        regD("Conserve Battery", b().cost(1).blk(7).skill().flag("nextTurnEnergy", 1).build(), b().cost(1).blk(10).skill().flag("nextTurnEnergy", 1).build());
        regD("Consume", b().cost(2).skill().flag("focus", 2).flag("orbSlots", -1).build(), b().cost(2).skill().flag("focus", 3).flag("orbSlots", -1).build());
        regD("Coolheaded", b().cost(1).draw(1).skill().flag("channelF", 1).build(), b().cost(1).draw(2).skill().flag("channelF", 1).build());
        regD("Core Surge", b().cost(1).dmg(11).flag("attack", 1).exhaust().power(PowerIds.ARTIFACT, 1).build(),
                b().cost(1).dmg(15).flag("attack", 1).exhaust().power(PowerIds.ARTIFACT, 1).build());
        regD("Darkness", b().cost(1).skill().flag("channelD", 1).build(), b().cost(1).skill().flag("channelD", 1).flag("triggerDarkPassive", 1).build());
        regD("Doom and Gloom", b().cost(2).dmg(10).all().flag("attack", 1).flag("channelD", 1).build(), b().cost(2).dmg(14).all().flag("attack", 1).flag("channelD", 1).build());
        regD("Double Energy", b().cost(1).skill().exhaust().flag("doubleEnergy", 1).build(), b().cost(0).skill().exhaust().flag("doubleEnergy", 1).build());
        regD("Undo", b().cost(2).blk(13).skill().power(PowerIds.EQUILIBRIUM, 1).build(), b().cost(2).blk(16).skill().power(PowerIds.EQUILIBRIUM, 1).build());
        regD("FTL", b().cost(0).dmg(5).flag("attack", 1).flag("ftl", 3).build(), b().cost(0).dmg(6).flag("attack", 1).flag("ftl", 4).build());
        regD("Fission", b().cost(0).skill().exhaust().flag("fission", 1).build(), b().cost(0).skill().exhaust().flag("fission", 2).build());
        regD("Force Field", b().cost(4).blk(12).skill().build(), b().cost(4).blk(16).skill().build());
        regD("Fusion", b().cost(2).skill().flag("channelP", 1).build(), b().cost(1).skill().flag("channelP", 1).build());
        regD("Genetic Algorithm", b().cost(1).blk(2).skill().exhaust().build(), b().cost(1).blk(2).skill().exhaust().build());
        regD("Glacier", b().cost(2).blk(7).skill().flag("channelF", 2).build(), b().cost(2).blk(10).skill().flag("channelF", 2).build());
        regD("Go for the Eyes", b().cost(0).dmg(3).flag("attack", 1).flag("goForTheEyes", 1).build(), b().cost(0).dmg(4).flag("attack", 1).flag("goForTheEyes", 2).build());
        regD("Hologram", b().cost(1).blk(3).skill().exhaust().approximate().build(), b().cost(1).blk(5).skill().approximate().build());
        regD("Hyperbeam", b().cost(2).dmg(26).all().flag("attack", 1).flag("focus", -3).build(), b().cost(2).dmg(34).all().flag("attack", 1).flag("focus", -3).build());
        regD("Leap", b().cost(1).blk(9).skill().build(), b().cost(1).blk(12).skill().build());
        regD("Lockon", b().cost(1).dmg(8).flag("attack", 1).flag("lockon", 2).build(), b().cost(1).dmg(11).flag("attack", 1).flag("lockon", 3).build());
        regD("Melter", b().cost(1).dmg(10).flag("attack", 1).flag("melter", 1).build(), b().cost(1).dmg(14).flag("attack", 1).flag("melter", 1).build());
        regD("Meteor Strike", b().cost(5).dmg(24).flag("attack", 1).flag("channelP", 3).build(), b().cost(5).dmg(30).flag("attack", 1).flag("channelP", 3).build());
        regD("Multi-Cast", b().xCost().skill().flag("evokeX", 1).build(), b().xCost().skill().flag("evokeX", 2).build());
        regD("Steam Power", b().cost(0).draw(2).skill().flag("addBurn", 1).build(), b().cost(0).draw(3).skill().flag("addBurn", 1).build());
        regD("Rainbow", b().cost(2).skill().exhaust().flag("channelL", 1).flag("channelF", 1).flag("channelD", 1).build(),
                b().cost(2).skill().flag("channelL", 1).flag("channelF", 1).flag("channelD", 1).build());
        regD("Rebound", b().cost(1).dmg(9).flag("attack", 1).build(), b().cost(1).dmg(12).flag("attack", 1).build());
        regD("Redo", b().cost(1).skill().flag("recursion", 1).build(), b().cost(0).skill().flag("recursion", 1).build());
        regD("Reinforced Body", b().xCost().blk(7).skill().flag("reinforcedBody", 1).build(), b().xCost().blk(9).skill().flag("reinforcedBody", 1).build());
        regD("Reprogram", b().cost(1).skill().flag("reprogram", 1).build(), b().cost(1).skill().flag("reprogram", 2).build());
        regD("Rip and Tear", b().cost(1).dmg(7).hits(2).flag("attack", 1).approximate().build(), b().cost(1).dmg(9).hits(2).flag("attack", 1).approximate().build());
        regD("Scrape", b().cost(1).dmg(7).draw(2).flag("attack", 1).approximate().build(), b().cost(1).dmg(10).draw(2).flag("attack", 1).approximate().build());
        regD("Skim", b().cost(1).draw(3).skill().build(), b().cost(1).draw(4).skill().build());
        regD("Stack", b().cost(1).blk(0).skill().flag("stack", 1).build(), b().cost(1).blk(3).skill().flag("stack", 1).build());
        regD("Steam", b().cost(0).blk(6).skill().flag("steamBarrier", 1).build(), b().cost(0).blk(8).skill().flag("steamBarrier", 1).build());
        regD("Streamline", b().cost(2).dmg(15).flag("attack", 1).build(), b().cost(2).dmg(20).flag("attack", 1).build());
        regD("Sunder", b().cost(3).dmg(24).flag("attack", 1).flag("sunder", 1).build(), b().cost(3).dmg(32).flag("attack", 1).flag("sunder", 1).build());
        regD("Sweeping Beam", b().cost(1).dmg(6).draw(1).all().flag("attack", 1).build(), b().cost(1).dmg(9).draw(1).all().flag("attack", 1).build());
        regD("Tempest", b().xCost().skill().exhaust().flag("tempest", 1).build(), b().xCost().skill().exhaust().flag("tempest", 2).build());
        regD("Thunder Strike", b().cost(3).dmg(7).flag("attack", 1).flag("thunderStrike", 1).approximate().build(),
                b().cost(3).dmg(9).flag("attack", 1).flag("thunderStrike", 1).approximate().build());
        regD("Turbo", b().cost(0).energy(2).skill().flag("addVoid", 1).build(), b().cost(0).energy(3).skill().flag("addVoid", 1).build());
    }

    private static void initWatcher() {
        regW("Strike_P", b().cost(1).dmg(6).flag("attack", 1).build(), b().cost(1).dmg(9).flag("attack", 1).build());
        regW("Defend_P", b().cost(1).blk(5).skill().build(), b().cost(1).blk(8).skill().build());
        regW("Eruption", b().cost(2).dmg(9).flag("attack", 1).flag("stance", 2).build(), b().cost(1).dmg(9).flag("attack", 1).flag("stance", 2).build());
        regW("Vigilance", b().cost(2).blk(8).skill().flag("stance", 1).build(), b().cost(2).blk(12).skill().flag("stance", 1).build());

        regW("BattleHymn", b().cost(1).exhaust().power(PowerIds.BATTLE_HYMN, 1).build(), b().cost(1).exhaust().power(PowerIds.BATTLE_HYMN, 1).build());
        regW("DevaForm", b().cost(3).exhaust().ethereal().power(PowerIds.DEVA_FORM, 1).build(), b().cost(3).exhaust().power(PowerIds.DEVA_FORM, 1).build());
        regW("Devotion", b().cost(1).exhaust().power(PowerIds.DEVOTION, 2).build(), b().cost(1).exhaust().power(PowerIds.DEVOTION, 3).build());
        regW("Fasting2", b().cost(2).exhaust().flag("fasting", 3).build(), b().cost(2).exhaust().flag("fasting", 4).build());
        regW("LikeWater", b().cost(1).exhaust().power(PowerIds.LIKE_WATER, 5).build(), b().cost(1).exhaust().power(PowerIds.LIKE_WATER, 7).build());
        regW("MentalFortress", b().cost(1).exhaust().power(PowerIds.MENTAL_FORTRESS, 4).build(), b().cost(1).exhaust().power(PowerIds.MENTAL_FORTRESS, 6).build());
        regW("Nirvana", b().cost(1).exhaust().power(PowerIds.NIRVANA, 3).build(), b().cost(1).exhaust().power(PowerIds.NIRVANA, 4).build());
        regW("Adaptation", b().cost(1).exhaust().power(PowerIds.RUSHDOWN, 2).build(), b().cost(0).exhaust().power(PowerIds.RUSHDOWN, 2).build());

        regW("Alpha", b().cost(1).skill().exhaust().flag("addBeta", 1).build(), b().cost(1).skill().exhaust().flag("addBeta", 1).build());
        regW("Blasphemy", b().cost(1).skill().exhaust().flag("blasphemy", 1).build(), b().cost(1).skill().exhaust().flag("blasphemy", 1).build());
        regW("BowlingBash", b().cost(1).dmg(7).flag("attack", 1).flag("bowlingBash", 1).build(), b().cost(1).dmg(10).flag("attack", 1).flag("bowlingBash", 1).build());
        regW("Brilliance", b().cost(1).dmg(12).flag("attack", 1).flag("brilliance", 1).build(), b().cost(1).dmg(16).flag("attack", 1).flag("brilliance", 1).build());
        regW("CarveReality", b().cost(1).dmg(6).flag("attack", 1).flag("addSmite", 1).build(), b().cost(1).dmg(10).flag("attack", 1).flag("addSmite", 1).build());
        regW("Conclude", b().cost(1).dmg(12).all().flag("attack", 1).flag("conclude", 1).build(), b().cost(1).dmg(16).all().flag("attack", 1).flag("conclude", 1).build());
        regW("Consecrate", b().cost(0).dmg(5).all().flag("attack", 1).build(), b().cost(0).dmg(8).all().flag("attack", 1).build());
        regW("Crescendo", b().cost(1).skill().exhaust().flag("stance", 2).build(), b().cost(0).skill().exhaust().flag("stance", 2).build());
        regW("CrushJoints", b().cost(1).dmg(8).flag("attack", 1).flag("crushJoints", 1).build(), b().cost(1).dmg(10).flag("attack", 1).flag("crushJoints", 2).build());
        regW("CutThroughFate", b().cost(1).dmg(7).draw(1).flag("attack", 1).flag("scry", 2).build(), b().cost(1).dmg(9).draw(1).flag("attack", 1).flag("scry", 3).build());
        regW("DeceiveReality", b().cost(1).blk(4).skill().flag("addSafety", 1).build(), b().cost(1).blk(7).skill().flag("addSafety", 1).build());
        regW("EmptyBody", b().cost(1).blk(7).skill().flag("stance", -1).build(), b().cost(1).blk(10).skill().flag("stance", -1).build());
        regW("EmptyFist", b().cost(1).dmg(9).flag("attack", 1).flag("stance", -1).build(), b().cost(1).dmg(14).flag("attack", 1).flag("stance", -1).build());
        regW("EmptyMind", b().cost(1).draw(2).skill().flag("stance", -1).build(), b().cost(1).draw(3).skill().flag("stance", -1).build());
        regW("Evaluate", b().cost(1).blk(6).skill().flag("addInsight", 1).build(), b().cost(1).blk(10).skill().flag("addInsight", 1).build());
        regW("FearNoEvil", b().cost(1).dmg(8).flag("attack", 1).flag("fearNoEvil", 1).build(), b().cost(1).dmg(11).flag("attack", 1).flag("fearNoEvil", 1).build());
        regW("FlurryOfBlows", b().cost(0).dmg(4).flag("attack", 1).build(), b().cost(0).dmg(6).flag("attack", 1).build());
        regW("FlyingSleeves", b().cost(1).dmg(4).hits(2).flag("attack", 1).build(), b().cost(1).dmg(6).hits(2).flag("attack", 1).build());
        regW("FollowUp", b().cost(1).dmg(7).flag("attack", 1).flag("followUp", 1).build(), b().cost(1).dmg(11).flag("attack", 1).flag("followUp", 1).build());
        regW("Halt", b().cost(0).blk(3).skill().flag("haltExtra", 9).build(), b().cost(0).blk(4).skill().flag("haltExtra", 14).build());
        regW("Indignation", b().cost(1).skill().flag("indignation", 3).build(), b().cost(1).skill().flag("indignation", 5).build());
        regW("InnerPeace", b().cost(1).skill().flag("innerPeace", 3).build(), b().cost(1).skill().flag("innerPeace", 4).build());
        regW("Judgement", b().cost(1).skill().flag("judgement", 30).build(), b().cost(1).skill().flag("judgement", 40).build());
        regW("JustLucky", b().cost(0).dmg(3).blk(2).flag("attack", 1).flag("scry", 1).build(), b().cost(0).dmg(4).blk(3).flag("attack", 1).flag("scry", 2).build());
        regW("LessonLearned", b().cost(2).dmg(10).flag("attack", 1).exhaust().build(), b().cost(2).dmg(13).flag("attack", 1).exhaust().build());
        regW("Meditate", b().cost(1).skill().flag("stance", 1).flag("conclude", 1).approximate().build(),
                b().cost(1).skill().flag("stance", 1).flag("conclude", 1).approximate().build());
        regW("Perseverance", b().cost(1).blk(5).skill().build(), b().cost(1).blk(7).skill().build());
        regW("Pray", b().cost(1).skill().flag("mantra", 3).flag("addInsight", 1).build(), b().cost(1).skill().flag("mantra", 4).flag("addInsight", 1).build());
        regW("PathToVictory", b().cost(1).skill().flag("mark", 8).build(), b().cost(1).skill().flag("mark", 11).build());
        regW("Prostrate", b().cost(0).blk(4).skill().flag("mantra", 2).build(), b().cost(0).blk(4).skill().flag("mantra", 3).build());
        regW("Protect", b().cost(2).blk(12).skill().build(), b().cost(2).blk(16).skill().build());
        regW("Ragnarok", b().cost(3).dmg(5).hits(5).flag("attack", 1).approximate().build(), b().cost(3).dmg(6).hits(6).flag("attack", 1).approximate().build());
        regW("ReachHeaven", b().cost(2).dmg(10).flag("attack", 1).flag("addThroughViolence", 1).build(),
                b().cost(2).dmg(15).flag("attack", 1).flag("addThroughViolence", 1).build());
        regW("Sanctity", b().cost(1).blk(6).skill().flag("sanctity", 2).build(), b().cost(1).blk(9).skill().flag("sanctity", 2).build());
        regW("SandsOfTime", b().cost(4).dmg(20).flag("attack", 1).build(), b().cost(4).dmg(26).flag("attack", 1).build());
        regW("SashWhip", b().cost(1).dmg(8).flag("attack", 1).flag("sashWhip", 1).build(), b().cost(1).dmg(10).flag("attack", 1).flag("sashWhip", 2).build());
        regW("Scrawl", b().cost(1).skill().exhaust().flag("scrawl", 1).build(), b().cost(0).skill().exhaust().flag("scrawl", 1).build());
        regW("SignatureMove", b().cost(2).dmg(30).flag("attack", 1).flag("signatureMove", 1).build(), b().cost(2).dmg(40).flag("attack", 1).flag("signatureMove", 1).build());
        regW("Vengeance", b().cost(1).skill().power(PowerIds.WRATH_NEXT_TURN, 1).flag("nextTurnDraw", 2).build(),
                b().cost(1).skill().power(PowerIds.WRATH_NEXT_TURN, 1).flag("nextTurnDraw", 3).build());
        regW("SpiritShield", b().cost(2).skill().flag("spiritShield", 3).build(), b().cost(2).skill().flag("spiritShield", 4).build());
        regW("Swivel", b().cost(2).blk(8).skill().flag("swivel", 1).build(), b().cost(2).blk(11).skill().flag("swivel", 1).build());
        regW("TalkToTheHand", b().cost(1).dmg(5).flag("attack", 1).exhaust().flag("blockReturn", 2).build(),
                b().cost(1).dmg(7).flag("attack", 1).exhaust().flag("blockReturn", 3).build());
        regW("Tantrum", b().cost(1).dmg(3).hits(3).flag("attack", 1).flag("stance", 2).build(),
                b().cost(1).dmg(3).hits(4).flag("attack", 1).flag("stance", 2).build());
        regW("ThirdEye", b().cost(1).blk(7).skill().flag("scry", 3).build(), b().cost(1).blk(9).skill().flag("scry", 5).build());
        regW("ClearTheMind", b().cost(1).skill().exhaust().flag("stance", 1).build(), b().cost(0).skill().exhaust().flag("stance", 1).build());
        regW("Vault", b().cost(3).skill().exhaust().flag("vault", 1).build(), b().cost(2).skill().exhaust().flag("vault", 1).build());
        regW("Wallop", b().cost(2).dmg(9).flag("attack", 1).flag("wallop", 1).build(), b().cost(2).dmg(12).flag("attack", 1).flag("wallop", 1).build());
        regW("WaveOfTheHand", b().cost(1).skill().power(PowerIds.WAVE_OF_THE_HAND, 1).build(), b().cost(1).skill().power(PowerIds.WAVE_OF_THE_HAND, 2).build());
        regW("Weave", b().cost(0).dmg(4).flag("attack", 1).build(), b().cost(0).dmg(6).flag("attack", 1).build());
        regW("WheelKick", b().cost(2).dmg(15).draw(2).flag("attack", 1).build(), b().cost(2).dmg(20).draw(2).flag("attack", 1).build());
        regW("WindmillStrike", b().cost(2).dmg(7).flag("attack", 1).build(), b().cost(2).dmg(10).flag("attack", 1).build());
        regW("Worship", b().cost(2).skill().flag("mantra", 5).build(), b().cost(2).skill().flag("mantra", 5).build());
        regW("WreathOfFlame", b().cost(1).skill().flag("vigor", 5).build(), b().cost(1).skill().flag("vigor", 8).build());
    }

    private static void initTemp() {
        regT("Shiv", b().cost(0).dmg(4).flag("attack", 1).flag("isShiv", 1).exhaust().build(),
                b().cost(0).dmg(6).flag("attack", 1).flag("isShiv", 1).exhaust().build());
        regT("Smite", b().cost(1).dmg(12).flag("attack", 1).exhaust().build(),
                b().cost(1).dmg(16).flag("attack", 1).exhaust().build());
        regT("Safety", b().cost(1).blk(12).skill().exhaust().build(),
                b().cost(1).blk(16).skill().exhaust().build());
        regT("Insight", b().cost(0).draw(2).skill().exhaust().build(),
                b().cost(0).draw(3).skill().exhaust().build());
        regT("Miracle", b().cost(0).energy(1).skill().exhaust().build(),
                b().cost(0).energy(2).skill().exhaust().build());
        regT("ThroughViolence", b().cost(0).dmg(20).flag("attack", 1).exhaust().build(),
                b().cost(0).dmg(30).flag("attack", 1).exhaust().build());
        regT("Beta", b().cost(2).skill().exhaust().flag("addOmega", 1).build(),
                b().cost(1).skill().exhaust().flag("addOmega", 1).build());
        regT("Omega", b().cost(3).exhaust().power(PowerIds.OMEGA, 50).build(),
                b().cost(3).exhaust().power(PowerIds.OMEGA, 60).build());
        regT("Expunger", b().cost(1).dmg(9).flag("attack", 1).build(),
                b().cost(1).dmg(15).flag("attack", 1).build());
    }

    static CardEffects.Effect lookupBase(String cardId) {
        CardEffects.Effect e = SILENT_BASE.get(cardId);
        if (e != null) return e;
        e = DEFECT_BASE.get(cardId);
        if (e != null) return e;
        e = WATCHER_BASE.get(cardId);
        if (e != null) return e;
        return TEMP_BASE.get(cardId);
    }

    static CardEffects.Effect lookupUpgraded(String cardId) {
        CardEffects.Effect e = SILENT_UPG.get(cardId);
        if (e != null) return e;
        e = DEFECT_UPG.get(cardId);
        if (e != null) return e;
        e = WATCHER_UPG.get(cardId);
        if (e != null) return e;
        return TEMP_UPG.get(cardId);
    }

    private ClassCardRegistries() {}
}
