package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class UnityNestedTransportV1Test {
    @Test fun wireIsCanonicalUniqueAndC11CannotDispatchIt() {
        val tokens=(0 until 16).map {UnityNestedWireV1.issue()}
        assertTrue(tokens.all {it.protocolVersion==1 && it.sessionToken.matches(Regex("[0-9a-f]{32}"))})
        assertEquals(16,tokens.map {it.sessionToken}.toSet().size)
        val one=tokens[0]
        assertFalse(one.matches(0,one.sessionToken))
        assertFalse(one.matches(1,null))
        assertFalse(one.matches(1,one.sessionToken+"0"))
        assertTrue(one.matches(1,one.sessionToken))
        assertThrows(IllegalStateException::class.java){one.rejectWithoutNativeConsumer()}
    }

    @Test fun staleNativeFinishFromIdenticalScanCannotCloseOrReleaseReplacement() {
        val local=UnityNestedTransportV1<Any>()
        val catalog=Any()
        val scan=local.replaceScan(catalog).current
        val closed=mutableListOf<String>()
        val one=local.prepare(scan,catalog)!!
        val old=local.publishTransport(one,catalog){closed+="old"}!!.owner
        val two=local.prepare(scan,catalog)!!
        assertTrue(local.accepts(old,catalog,1,one.wire.sessionToken))
        val opened=local.publishTransport(two,catalog){closed+="new"}!!
        assertSame(old.handle,opened.retired)
        assertNull(local.finish(1,one.wire.sessionToken))
        assertNull(local.finish(2,two.wire.sessionToken))
        assertFalse(local.accepts(old,catalog,1,two.wire.sessionToken))
        assertTrue(local.accepts(opened.owner,catalog,1,two.wire.sessionToken))
        assertTrue(old.handle.releaseRetired())
        assertEquals(listOf("old"),closed)
        assertSame(opened.owner.handle,local.finish(1,two.wire.sessionToken))
        assertNull(local.finish(1,two.wire.sessionToken))
        assertTrue(opened.owner.handle.releaseRetired())
        assertEquals(listOf("old","new"),closed)
    }

    @Test fun forgedPreparedTokenCannotUseAnAdmittedKotlinTicket() {
        val local=UnityNestedTransportV1<Any>()
        val catalog=Any()
        val scan=local.replaceScan(catalog).current
        val one=local.prepare(scan,catalog)!!
        val forged=UnityNestedTransportV1.Prepared(UnityNestedWireV1.issue(),one.ticket)
        assertNull(local.publishTransport(forged,catalog){error("forged token")})
        assertFalse(local.cancelPrepare(forged))
        assertNotNull(local.publishTransport(one,catalog){})
    }

    @Test fun sameCatalogNewScanRevokesWireInFlightEvenWithoutNativeFinish() {
        val local=UnityNestedTransportV1<Any>()
        val catalog=Any()
        val first=local.replaceScan(catalog).current
        val one=local.prepare(first,catalog)!!
        val old=local.publishTransport(one,catalog){}!!.owner
        val pending=local.prepare(first,catalog)!!
        val after=local.replaceScan(catalog)
        assertSame(old.handle,after.retired)
        assertFalse(local.accepts(old,catalog,1,one.wire.sessionToken))
        assertNull(local.publishTransport(pending,catalog){error("wrong scan")})
        assertNull(local.invalidateScan(first))
        val next=local.prepare(after.current,catalog)!!
        assertTrue(local.cancelPrepare(next))
        assertNull(local.finish(1,one.wire.sessionToken))
        assertTrue(old.handle.releaseRetired())
    }
}
