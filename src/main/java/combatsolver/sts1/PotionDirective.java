package combatsolver.sts1;

/**
 * 逐瓶药水策略（参考 STS2 CombatSolver 单人模式）：
 * - SMART：智能使用（仅当省血/清场收益超过药水机会成本时采用）
 * - PROTECTED：禁用/保护（本场不纳入搜索，留给精英或 Boss）
 * - FORCED：强制使用（优先选择用掉该药水的路线）
 */
enum PotionDirective {
    SMART,
    PROTECTED,
    FORCED;

    PotionDirective next() {
        switch (this) {
            case SMART:
                return PROTECTED;
            case PROTECTED:
                return FORCED;
            default:
                return SMART;
        }
    }

    String label() {
        switch (this) {
            case PROTECTED:
                return "✕ 禁用保护";
            case FORCED:
                return "✓ 强制使用";
            default:
                return "— 智能使用";
        }
    }
}