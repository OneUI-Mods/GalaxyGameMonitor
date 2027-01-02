package net.ryuya_dev.galaxygamemonitor

/**
 * スタック操作は必ずホストのモニター、次にライフサイクルロックの順で行う。
 * 退避時は変更を止めて対象を確定し、ロックを一度解放してから各モニターを取得する。
 */
internal class SdhmsRuleLifecycle(
    private val monitorOf: (Any) -> Any,
    private val active: (Any) -> Boolean,
    private val contains: (Any, ThermalDomain, Any) -> Boolean,
    private val add: (Any, Any) -> Unit,
) {
    private data class Entry(val stack: Any, val domain: ThermalDomain)

    private val lock = Any()
    private val omitted = LinkedHashMap<Any, Entry>()
    @Volatile var retired = false
        private set

    fun change(stack: Any, action: () -> Unit) {
        synchronized(monitorOf(stack)) {
            synchronized(lock) {
                if (!retired) action()
            }
        }
    }

    /** 除外と記録を同じ排他区間で実行する。 */
    fun remember(rule: Any, stack: Any, domain: ThermalDomain): Boolean = synchronized(lock) {
        !retired && omitted.put(rule, Entry(stack, domain)) == null
    }

    fun forget(rule: Any, stack: Any): Boolean = synchronized(lock) {
        omitted[rule]?.stack === stack && omitted.remove(rule) != null
    }

    fun hasOmitted(domain: ThermalDomain): Boolean = synchronized(lock) {
        omitted.values.any { it.domain == domain }
    }

    /** 設定変更時は change 内で呼ぶ。復元に失敗した分だけ再試行できるように残す。 */
    fun restore(stack: Any, domain: ThermalDomain) {
        val rules = omitted.filterValues { it.stack === stack && it.domain == domain }.keys
        for (rule in rules) restoreRule(rule, stack, domain)
    }

    private fun restoreRule(rule: Any, stack: Any, domain: ThermalDomain) {
        if (active(rule) && !contains(stack, domain, rule)) {
            add(stack, rule)
            check(contains(stack, domain, rule)) { "SDHMS rule was not restored" }
        }
        omitted.remove(rule)
    }

    fun retire(onFailure: (Throwable) -> Unit): Boolean {
        val pending = synchronized(lock) {
            retired = true
            omitted.toList()
        }
        for ((rule, entry) in pending) {
            runCatching {
                synchronized(monitorOf(entry.stack)) {
                    synchronized(lock) {
                        if (omitted[rule] === entry) restoreRule(rule, entry.stack, entry.domain)
                    }
                }
            }.onFailure(onFailure)
        }
        return synchronized(lock) {
            // 復元できない場合は旧世代を維持し、次回の退避で再試行する。
            retired = omitted.isEmpty()
            retired
        }
    }
}
