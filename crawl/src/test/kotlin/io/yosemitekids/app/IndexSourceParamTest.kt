package io.yosemitekids.app

import io.yosemitekids.app.data.IndexSourceParam
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IndexSourceParamTest {

    @Test fun `every shape of whitelist id makes the trip`() {
        for (id in listOf("UCHnj59g7jezwTy5GeL8EA_g", "@natgeokids", "@BBC.Earth", "user/scishowkids", "c/microcosmos")) {
            assertEquals(id, IndexSourceParam.read(IndexSourceParam.path(id)))
            // The hub reads the bare query, a device the whole target.
            assertEquals(id, IndexSourceParam.read(IndexSourceParam.path(id).substringAfter('?')))
        }
    }

    @Test fun `a YouTube id is asked for exactly as older builds ask`() {
        assertEquals("/index?source=UCabc-_1", IndexSourceParam.path("UCabc-_1"))
    }

    @Test fun `a path, a long id and junk are refused`() {
        assertNull(IndexSourceParam.read(IndexSourceParam.path("../../shared_prefs/x")))
        assertNull(IndexSourceParam.read(IndexSourceParam.path("a b")))
        assertNull(IndexSourceParam.read(IndexSourceParam.path("x".repeat(101))))
        assertNull(IndexSourceParam.read("/index?source=%zz"))
        assertNull(IndexSourceParam.read("/index?resource=UCabc"))
        assertNull(IndexSourceParam.read("/index"))
    }
}
