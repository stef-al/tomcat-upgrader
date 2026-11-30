package aQute.bnd.annotation.spi;
import java.lang.annotation.*;
@Retention(RetentionPolicy.CLASS) @Target({ElementType.TYPE, ElementType.PACKAGE})
public @interface ServiceConsumer { Class<?> value(); String resolution() default ""; String cardinality() default ""; }
