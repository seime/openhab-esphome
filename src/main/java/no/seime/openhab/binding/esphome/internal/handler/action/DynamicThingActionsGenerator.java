package no.seime.openhab.binding.esphome.internal.handler.action;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.openhab.core.automation.annotation.ActionInput;
import org.openhab.core.automation.annotation.RuleAction;
import org.openhab.core.thing.binding.ThingActionsScope;

import com.google.common.base.CaseFormat;

import io.esphome.api.ListEntitiesServicesArgument;
import io.esphome.api.ListEntitiesServicesResponse;
import io.esphome.api.ServiceArgType;
import net.bytebuddy.ByteBuddy;
import net.bytebuddy.description.annotation.AnnotationDescription;
import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.dynamic.DynamicType;
import net.bytebuddy.dynamic.loading.ClassLoadingStrategy;
import net.bytebuddy.dynamic.scaffold.InstrumentedType;
import net.bytebuddy.implementation.Implementation;
import net.bytebuddy.implementation.SuperMethodCall;
import net.bytebuddy.implementation.attribute.MethodAttributeAppender;
import net.bytebuddy.implementation.bytecode.ByteCodeAppender;
import net.bytebuddy.jar.asm.MethodVisitor;
import net.bytebuddy.jar.asm.Opcodes;
import net.bytebuddy.matcher.ElementMatchers;
import no.seime.openhab.binding.esphome.internal.handler.ESPHomeHandler;

/**
 * Generates the Thing actions of an ESPHome device: a subclass of {@link ESPHomeThingActions} with one method per
 * user-defined device action (api.actions).
 * <p>
 * openHAB only looks at the methods declared by the actions class itself and does not inherit
 * {@link ThingActionsScope}, so the generated class carries the scope annotation and redeclares the inherited
 * firmware upgrade action.
 */
public class DynamicThingActionsGenerator {

    static final String GENERATED_CLASS_NAME = "no.seime.openhab.binding.esphome.internal.handler.action.GeneratedESPHomeThingActions";

    private static final String FIRMWARE_UPGRADE_METHOD = "upgradeFirmware";

    public static ESPHomeThingActions generateThingActions(List<ListEntitiesServicesResponse> deviceActions,
            ESPHomeHandler handler, ClassLoader thingActionClassLoader) throws ReflectiveOperationException {

        AnnotationDescription scope = AnnotationDescription.Builder.ofType(ThingActionsScope.class)
                .define("name", ESPHomeThingActions.SCOPE).build();

        DynamicType.Builder<ESPHomeThingActions> builder = new ByteBuddy().subclass(ESPHomeThingActions.class)
                .name(GENERATED_CLASS_NAME).annotateType(scope).method(ElementMatchers.named(FIRMWARE_UPGRADE_METHOD))
                .intercept(SuperMethodCall.INSTANCE)
                .attribute(MethodAttributeAppender.ForInstrumentedMethod.INCLUDING_RECEIVER);

        Set<String> usedMethodNames = reservedMethodNames();
        for (ListEntitiesServicesResponse action : deviceActions) {
            String methodName = uniqueMethodName(action.getName(), usedMethodNames);
            builder = defineActionMethod(builder, action, methodName);
        }

        ESPHomeThingActions instance = builder.make()
                .load(thingActionClassLoader, ClassLoadingStrategy.Default.INJECTION).getLoaded()
                .getDeclaredConstructor(ESPHomeHandler.class).newInstance(handler);
        instance.setDeviceActions(deviceActions);
        return instance;
    }

    private static DynamicType.Builder<ESPHomeThingActions> defineActionMethod(
            DynamicType.Builder<ESPHomeThingActions> builder, ListEntitiesServicesResponse action, String methodName) {
        String label = CaseFormat.LOWER_UNDERSCORE.to(CaseFormat.UPPER_CAMEL, action.getName().replace("_", " "));
        String description = String.format("Executes the api.actions.'%s' action on the device", action.getName());
        AnnotationDescription ruleAction = AnnotationDescription.Builder.ofType(RuleAction.class).define("label", label)
                .define("description", description).build();

        DynamicType.Builder.MethodDefinition.ParameterDefinition<ESPHomeThingActions> methodBuilder = builder
                .defineMethod(methodName, void.class, Modifier.PUBLIC);

        for (ListEntitiesServicesArgument arg : action.getArgsList()) {
            AnnotationDescription inputAnnotation = AnnotationDescription.Builder.ofType(ActionInput.class)
                    .define("name", arg.getName()).define("label", arg.getName())
                    .define("description",
                            formatDataType(arg)
                                    + (isArrayType(arg.getType()) ? " (array, separate values with comma)" : ""))
                    .build();

            methodBuilder = methodBuilder.withParameter(mapServiceArgumentTypeToJavaType(arg.getType()), arg.getName())
                    .annotateParameter(inputAnnotation);
        }

        return methodBuilder.intercept(new ParameterMapImplementation(action.getName(), action.getArgsList()))
                .annotateMethod(ruleAction);
    }

    /**
     * Names a generated method must not use: those of the firmware upgrade action and of the inherited methods, which
     * a generated method would otherwise override.
     */
    private static Set<String> reservedMethodNames() {
        Set<String> names = new HashSet<>();
        for (Class<?> c = ESPHomeThingActions.class; c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                names.add(m.getName());
            }
        }
        for (Method m : ESPHomeThingActions.class.getMethods()) {
            names.add(m.getName());
        }
        return names;
    }

    /**
     * The device action name in lowerCamelCase, with a "Device" suffix if that name is already taken, e.g. by the
     * firmware upgrade action for a device action named {@code upgrade_firmware}.
     */
    static String uniqueMethodName(String actionName, Set<String> usedMethodNames) {
        String base = CaseFormat.LOWER_UNDERSCORE.to(CaseFormat.LOWER_CAMEL, actionName);
        String name = base;
        for (int i = 1; usedMethodNames.contains(name); i++) {
            name = base + "Device" + (i == 1 ? "" : String.valueOf(i));
        }
        usedMethodNames.add(name);
        return name;
    }

    private static boolean isArrayType(ServiceArgType type) {
        return type == ServiceArgType.SERVICE_ARG_TYPE_INT_ARRAY || type == ServiceArgType.SERVICE_ARG_TYPE_BOOL_ARRAY
                || type == ServiceArgType.SERVICE_ARG_TYPE_STRING_ARRAY
                || type == ServiceArgType.SERVICE_ARG_TYPE_FLOAT_ARRAY;
    }

    private static String formatDataType(ListEntitiesServicesArgument arg) {
        return stripEnumPrefix(arg.getType());
    }

    public static String stripEnumPrefix(ServiceArgType argType) {
        String toRemove = "SERVICE_ARG_TYPE";
        return argType.toString().substring(toRemove.length() + 1);
    }

    private static Class<?> mapServiceArgumentTypeToJavaType(ServiceArgType type) {
        switch (type) {
            case SERVICE_ARG_TYPE_BOOL:
                return Boolean.class;
            case SERVICE_ARG_TYPE_INT:
                return Integer.class;
            case SERVICE_ARG_TYPE_FLOAT:
                return Float.class;
            case SERVICE_ARG_TYPE_STRING:
            case SERVICE_ARG_TYPE_INT_ARRAY:
            case SERVICE_ARG_TYPE_BOOL_ARRAY:
            case SERVICE_ARG_TYPE_STRING_ARRAY:
            case SERVICE_ARG_TYPE_FLOAT_ARRAY:
            default:
                return String.class;
        }
    }

    /**
     * Custom ByteBuddy implementation that generates bytecode to:
     * 1. Create a HashMap
     * 2. Put all method parameters into the map with their names as keys
     * 3. Call this.executeAction(actionName, map)
     * <p>
     * All parameters are reference types (see {@link #mapServiceArgumentTypeToJavaType}), so each takes one slot.
     */
    private record ParameterMapImplementation(String actionName,
            List<ListEntitiesServicesArgument> arguments) implements Implementation {

        @Override
        public InstrumentedType prepare(InstrumentedType instrumentedType) {
            return instrumentedType;
        }

        @Override
        public ByteCodeAppender appender(Target implementationTarget) {
            return new ByteCodeAppender() {
                @Override
                public Size apply(MethodVisitor methodVisitor, Context implementationContext,
                        MethodDescription instrumentedMethod) {

                    // Create new HashMap and store it in the local variable after 'this' and all parameters
                    methodVisitor.visitTypeInsn(Opcodes.NEW, "java/util/HashMap");
                    methodVisitor.visitInsn(Opcodes.DUP);
                    methodVisitor.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/util/HashMap", "<init>", "()V", false);
                    int mapSlot = 1 + arguments.size();
                    methodVisitor.visitVarInsn(Opcodes.ASTORE, mapSlot);

                    // For each parameter, add it to the map
                    int paramSlot = 1; // 0 is 'this'
                    for (ListEntitiesServicesArgument arg : arguments) {
                        methodVisitor.visitVarInsn(Opcodes.ALOAD, mapSlot);
                        methodVisitor.visitLdcInsn(arg.getName());
                        methodVisitor.visitVarInsn(Opcodes.ALOAD, paramSlot++);
                        methodVisitor.visitMethodInsn(Opcodes.INVOKEINTERFACE, "java/util/Map", "put",
                                "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;", true);
                        methodVisitor.visitInsn(Opcodes.POP); // Discard return value
                    }

                    // Call this.executeAction(actionName, map)
                    methodVisitor.visitVarInsn(Opcodes.ALOAD, 0);
                    methodVisitor.visitLdcInsn(actionName);
                    methodVisitor.visitVarInsn(Opcodes.ALOAD, mapSlot);
                    methodVisitor.visitMethodInsn(Opcodes.INVOKEVIRTUAL,
                            implementationTarget.getInstrumentedType().getInternalName(), "executeAction",
                            "(Ljava/lang/String;Ljava/util/Map;)V", false);

                    methodVisitor.visitInsn(Opcodes.RETURN);

                    return new Size(4, mapSlot + 1); // Max stack size, max locals
                }
            };
        }
    }
}
