package server.config;

import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.ValueDeserializerModifier;
import tools.jackson.databind.deser.std.DelegatingDeserializer;

/**
 * Enum values in request bodies must be exactly a constant's name: Jackson would otherwise
 * accept surrounding whitespace ("Lake ", " Lake", "Lake\n"). Anything else that is not a
 * string (numbers are refused by {@code FAIL_ON_NUMBERS_FOR_ENUMS}) goes to Jackson's own
 * enum deserializer.
 */
final class StrictEnumDeserializer extends DelegatingDeserializer {

    private final Class<?> enumType;

    StrictEnumDeserializer(ValueDeserializer<?> delegate, Class<?> enumType) {
        super(delegate);
        this.enumType = enumType;
    }

    /** Wraps Jackson's deserializer of every enum type. */
    static ValueDeserializerModifier modifier() {
        return new ValueDeserializerModifier() {
            @Override
            public ValueDeserializer<?> modifyEnumDeserializer(DeserializationConfig config, JavaType type,
                                                               BeanDescription.Supplier description,
                                                               ValueDeserializer<?> deserializer) {
                return new StrictEnumDeserializer(deserializer, type.getRawClass());
            }
        };
    }

    @Override
    protected ValueDeserializer<?> newDelegatingInstance(ValueDeserializer<?> newDelegatee) {
        return new StrictEnumDeserializer(newDelegatee, enumType);
    }

    @Override
    public Object deserialize(JsonParser p, DeserializationContext ctxt) throws JacksonException {
        if (p.currentToken() != JsonToken.VALUE_STRING) {
            return super.deserialize(p, ctxt);
        }
        String text = p.getString();
        for (Object constant : enumType.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(text)) {
                return constant;
            }
        }
        return ctxt.handleWeirdStringValue(enumType, text, "not exactly the name of one of the values");
    }
}
