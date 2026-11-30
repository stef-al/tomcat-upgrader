package aQute.bnd.annotation.spi;
import java.lang.annotation.*;
@Retention(RetentionPolicy.CLASS) @Target({ElementType.TYPE, ElementType.PACKAGE})
public @interface ServiceProvider { Class<?> value(); String resolution() default ""; }
