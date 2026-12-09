package io.vtz.apitest.interfaces.cli;

import io.vtz.apitest.domain.shard.ShardSpec;
import picocli.CommandLine.ITypeConverter;
import picocli.CommandLine.TypeConversionException;

final class ShardSpecConverter implements ITypeConverter<ShardSpec> {
    @Override
    public ShardSpec convert(String value) {
        try {
            return ShardSpec.parse(value);
        } catch (IllegalArgumentException e) {
            throw new TypeConversionException(e.getMessage());
        }
    }
}
