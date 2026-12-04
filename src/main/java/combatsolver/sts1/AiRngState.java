package combatsolver.sts1;

import com.badlogic.gdx.math.RandomXS128;

import java.util.Collections;
import java.util.List;

/**
 * 不可变 RNG 状态值对象（对应 com.megacrit.cardcrawl.random.Random 内部 RandomXS128 的 s0/s1）。
 *
 * 严格遵循铁律：
 * - 只读抓取实机 RNG 状态，绝不调用 AbstractDungeon.aiRng / shuffleRng 消费游戏随机流；
 * - 重放时通过 Cursor 在独立克隆的 RandomXS128(s0, s1) 上按与游戏字节码逐位一致的方法消费随机。
 */
final class AiRngState {

    static final AiRngState NONE = new AiRngState(0L, 0L, false);

    final long s0;
    final long s1;
    final boolean valid;

    AiRngState(long s0, long s1) {
        this(s0, s1, true);
    }

    AiRngState(long s0, long s1, boolean valid) {
        this.s0 = s0;
        this.s1 = s1;
        this.valid = valid;
    }

    Cursor openCursor() {
        return valid ? new Cursor(s0, s1) : null;
    }

    /** 独立可变重放游标：内部方法与 desktop-1.0.jar com.megacrit.cardcrawl.random.Random 逐位一致。 */
    static final class Cursor {
        private final RandomXS128 xs;
        private int draws;

        Cursor(long s0, long s1) {
            this.xs = new RandomXS128(s0, s1);
            this.draws = 0;
        }

        /** 等价于 Random.random(int range)：xs.nextInt(range + 1)，含两端 [0, range]。 */
        int random(int range) {
            draws++;
            return xs.nextInt(range + 1);
        }

        /** 等价于 Random.random(int start, int end)：start + xs.nextInt(end - start + 1)，含两端 [start, end]。 */
        int random(int start, int end) {
            draws++;
            return start + xs.nextInt(end - start + 1);
        }

        /** 等价于 Random.randomBoolean()：xs.nextBoolean()。 */
        boolean randomBoolean() {
            draws++;
            return xs.nextBoolean();
        }

        /** 等价于 Random.randomBoolean(float chance)：xs.nextFloat() < chance。 */
        boolean randomBoolean(float chance) {
            draws++;
            return xs.nextFloat() < chance;
        }

        /** 等价于 Random.randomLong()：xs.nextLong()（用于 CardGroup.shuffle 确定性洗牌）。 */
        long randomLong() {
            draws++;
            return xs.nextLong();
        }

        /** 按 STS1 CardGroup.shuffle(shuffleRng) 逐位一致地洗牌。 */
        <T> void shuffleList(List<T> list) {
            if (list == null || list.size() <= 1) {
                return;
            }
            Collections.shuffle(list, new java.util.Random(randomLong()));
        }

        int drawCount() {
            return draws;
        }

        AiRngState snapshot() {
            return new AiRngState(xs.getState(0), xs.getState(1), true);
        }
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (!(obj instanceof AiRngState)) {
            return false;
        }
        AiRngState other = (AiRngState) obj;
        return valid == other.valid && (!valid || (s0 == other.s0 && s1 == other.s1));
    }

    @Override
    public int hashCode() {
        if (!valid) {
            return 0;
        }
        int h = (int) (s0 ^ (s0 >>> 32));
        h = 31 * h + (int) (s1 ^ (s1 >>> 32));
        return h;
    }

    @Override
    public String toString() {
        return valid ? (s0 + ":" + s1) : "NONE";
    }
}
