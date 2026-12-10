package io.vtz.apitest.domain.shard;

public record ShardSpec(int index, int count) {
    public ShardSpec {
        if (count < 1 || index < 1 || index > count) {
            throw new IllegalArgumentException(
                    "invalid shard " + index + "/" + count + ", expected k/n with 1 <= k <= n");
        }
    }

    public static ShardSpec parse(String text) {
        String[] parts = text.split("/", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("invalid shard '" + text + "', expected k/n such as 2/4");
        }
        try {
            return new ShardSpec(Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim()));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("invalid shard '" + text + "', expected k/n such as 2/4", e);
        }
    }

    public String label() {
        return "shard-" + index + "-of-" + count;
    }

    @Override
    public String toString() {
        return index + "/" + count;
    }
}
