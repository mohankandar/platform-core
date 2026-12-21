package proof;

import org.springframework.core.convert.converter.Converter;
import org.springframework.core.convert.support.GenericConversionService;
import org.springframework.security.jackson.SecurityJacksonModules;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.jsontype.BasicPolymorphicTypeValidator;

import java.nio.charset.StandardCharsets;

/**
 * Session attributes as JSON, never Java serialisation: Spring Session JDBC's supported extension point
 * ({@code JdbcIndexedSessionRepository.setConversionService}) with Spring Security's own Jackson 3 modules
 * ({@code SecurityJacksonModules.getModules(classLoader, validator)}). Polymorphic types are read only when the
 * allow-list validator lets them: Spring Security's own types, which its modules add, and our principal.
 */
public final class JsonSessionConversion {

    private JsonSessionConversion() {
    }

    public static JsonMapper mapper() {
        ClassLoader loader = JsonSessionConversion.class.getClassLoader();
        BasicPolymorphicTypeValidator.Builder allow = BasicPolymorphicTypeValidator.builder()
                .allowIfSubType(PlatformAuthentication.class);
        return JsonMapper.builder().addModules(SecurityJacksonModules.getModules(loader, allow)).build();
    }

    public static GenericConversionService conversionService() {
        JsonMapper mapper = mapper();
        GenericConversionService conversion = new GenericConversionService();
        conversion.addConverter(Object.class, byte[].class,
                (Converter<Object, byte[]>) value -> mapper.writeValueAsBytes(value));
        conversion.addConverter(byte[].class, Object.class,
                (Converter<byte[], Object>) bytes -> {
                    // Java serialisation is never run: these bytes go to Jackson only, which refuses anything not JSON.
                    // The stream magic 0xACED gets its own clear message (a row written by Java serialisation).
                    if (bytes.length > 1 && bytes[0] == (byte) 0xAC && bytes[1] == (byte) 0xED) {
                        throw new IllegalArgumentException("a Java-serialised session attribute is refused");
                    }
                    return mapper.readValue(new String(bytes, StandardCharsets.UTF_8), Object.class);
                });
        return conversion;
    }
}
