package chinese.steel.com.net;

import net.minecraft.network.FriendlyByteBuf;

/**
 * 报文读端的公共校验：把「报文里声明的条目数」收敛到安全区间。
 *
 * <h2>为什么必须收敛</h2>
 * 批量报文（雷达接触 / 打击范围 / 武器特效）都是「varint 条数 + 逐条字段」的格式，
 * 读端按声明的条数 {@code new int[n]} 一次性分配。声明值是<b>不可信输入</b>：
 * <ul>
 *   <li>负数 → {@code NegativeArraySizeException}；</li>
 *   <li>超大值 → {@code OutOfMemoryError}（远比解码失败难恢复，整端进程都不安全）；</li>
 *   <li>大于实际字节数 → 循环里 {@code IndexOutOfBoundsException}。</li>
 * </ul>
 * 三者都发生在 {@code PacketType.read} 里、任何业务校验之前，因此必须在分配之前收敛。
 *
 * <h2>为什么是「夹紧」而不是拒收</h2>
 * 拒收（抛 {@code DecoderException}）会让对端直接断线，一次弱网半包就变成踢人；
 * 夹紧的好处是<b>合法报文完全不受影响</b>（上限都取自写入端的真实上限并留余量），
 * 畸形报文退化为「只读前 N 条」，剩下的字节随本包一起丢弃，连接继续可用。
 *
 * <p>上限一律写成「写入端常量的若干倍」而不是精确等于：写入端将来放宽批量大小
 * （例如雷达目标数上调）时不会因为一个偷偷的截断变成「雷达少了几个目标」这种
 * 不报错的静默故障。
 */
final class PayloadCodec {

    private PayloadCodec() {
    }

    /**
     * 读一个条目数并收敛到 {@code [0, max]}。
     *
     * @param buf 报文缓冲（当前位置必须是条数 varint）
     * @param max 允许的最大条数（应显著大于写入端的真实上限）
     * @return 可直接用于分配数组 / 循环的条数
     */
    static int count(FriendlyByteBuf buf, int max) {
        int n = buf.readVarInt();
        if (n <= 0) {
            return 0;
        }
        return Math.min(n, max);
    }
}
