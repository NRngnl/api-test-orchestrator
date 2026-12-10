package io.vtz.apitest.domain.shard;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ShardSpecTest {
    @Test
    void parsesOneBasedIndexAndCount() {
        ShardSpec shard = ShardSpec.parse("2/4");

        assertEquals(new ShardSpec(2, 4), shard);
        assertEquals("shard-2-of-4", shard.label());
        assertEquals("2/4", shard.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0/4", "5/4", "2/0", "-1/4", "2/-4", "junk", "a/b", "2", "2/", "/4", "2/4/6", ""})
    void rejectsMalformedOrOutOfRangeShards(String text) {
        assertThrows(IllegalArgumentException.class, () -> ShardSpec.parse(text));
    }
}
