package io.github.kanabig.curtaincall.round.domain;

/** 라운드에서 뛴 봇들의 반응 간격 분포 요약(ms). */
public record ReactionProfile(int bots, long min, long median, long p90, long max) {

    /** round 행에 넣는 한 줄 표기. {@code bots,min,median,p90,max} */
    public String encode() {
        return bots + "," + min + "," + median + "," + p90 + "," + max;
    }

    /** {@link #encode()}의 반대. 비었거나 형식이 다르면 null. */
    public static ReactionProfile decode(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String[] p = text.split(",");
        if (p.length != 5) {
            return null;
        }
        try {
            return new ReactionProfile(
                    Integer.parseInt(p[0]),
                    Long.parseLong(p[1]),
                    Long.parseLong(p[2]),
                    Long.parseLong(p[3]),
                    Long.parseLong(p[4]));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
