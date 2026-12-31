package com.x.feature.wechat

import com.x.adapt.wechat.WeChatSymbols
import com.x.core.Reflect
import com.x.feature.FeatureContext
import java.lang.reflect.Method

/** 通过消息服务工厂与服务定位表解析宿主内部存储实例。 */
internal object ServiceStorageLocator {

    fun locate(context: FeatureContext, storageType: Class<*>): Any? {
        val locator = serviceLocator(context) ?: return null
        val factory = factoryFor(context, storageType) ?: return null
        for (key in storageKeys(factory, storageType)) {
            val service = runCatching { Reflect.invoke(null, locator, key) }.getOrNull() ?: continue
            val candidate = runCatching { Reflect.invoke(service, factory) }.getOrNull() ?: continue
            if (storageType.isInstance(candidate)) return candidate
        }
        return null
    }

    private fun serviceLocator(context: FeatureContext): Method? {
        val clazz = Reflect.classOf(WeChatSymbols.SERVICE_LOCATOR, context.loader) ?: return null
        return Reflect.matchingMethods(clazz) {
            Reflect.isStatic(it) && it.name == "v" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Class::class.java
        }.firstOrNull()
    }

    private fun factoryFor(context: FeatureContext, storageType: Class<*>): Method? {
        val clazz = Reflect.classOf(WeChatSymbols.MESSAGE_SERVICE, context.loader) ?: return null
        val candidates = Reflect.matchingMethods(clazz) {
            it.parameterTypes.isEmpty() && !Reflect.isVoid(it)
        }
        return candidates.firstOrNull { it.returnType == storageType }
                ?: candidates.firstOrNull { storageType.isAssignableFrom(it.returnType) }
    }

    private fun storageKeys(factory: Method, storageType: Class<*>): List<Class<*>> {
        val keys = LinkedHashSet<Class<*>>()
        keys.add(storageType)
        keys.add(factory.returnType)
        var owner: Class<*>? = factory.declaringClass
        while (owner != null && owner != Any::class.java) {
            keys.add(owner)
            keys.addAll(owner.interfaces)
            owner = owner.superclass
        }
        keys.addAll(factory.returnType.interfaces)
        return keys.toList()
    }
}
