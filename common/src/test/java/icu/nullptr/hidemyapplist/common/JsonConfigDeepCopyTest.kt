package icu.nullptr.hidemyapplist.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonConfigDeepCopyTest {
    @Test
    fun deepCopyDoesNotShareMutableCollections() {
        val original = JsonConfig()
        original.scope["com.foo"] = JsonConfig.AppConfig(
            extraAppList = mutableSetOf("a"),
        )
        original.templates["t"] = JsonConfig.Template(false, setOf("b"))

        val copy = original.deepCopy()
        copy.scope["com.foo"]!!.extraAppList.add("mutated")
        copy.templates["t"] = JsonConfig.Template(true, setOf("c"))

        assertTrue("a" in original.scope["com.foo"]!!.extraAppList)
        assertEquals(1, original.scope["com.foo"]!!.extraAppList.size)
        assertEquals(false, original.templates["t"]!!.isWhitelist)
        assertNotSame(original.scope["com.foo"], copy.scope["com.foo"])
    }
}
