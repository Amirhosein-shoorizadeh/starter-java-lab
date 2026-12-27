package edu.softwarelab.starter.validation;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;

import java.io.IOException;
import java.math.BigDecimal;

/** همان قاعده‌ی {@link StrictLongDeserializer} برای فیلدهای BigDecimal. */
public class StrictAmountDeserializer extends JsonDeserializer<BigDecimal> {
    @Override
    public BigDecimal deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (parser.currentToken() != JsonToken.VALUE_NUMBER_INT) {
            return (BigDecimal) context.handleUnexpectedToken(BigDecimal.class, parser);
        }
        return BigDecimal.valueOf(parser.getLongValue());
    }
}
