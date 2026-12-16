package io.github.kivotos.studio

import org.junit.Assert.*
import org.junit.Test

class NestedPacketCoordinatorV1Test {
    @Test fun actualStaticAbiRemainsDormant() {
        val api=UnityNestedJniV1::class.java
        val descriptors=api.declaredMethods.filter {
            java.lang.reflect.Modifier.isPublic(it.modifiers) && java.lang.reflect.Modifier.isStatic(it.modifiers)
        }.map { m -> m.name+"("+m.parameterTypes.joinToString(","){it.name}+"):"+m.returnType.name }
        assertEquals(5,descriptors.size)
        assertEquals(setOf("capabilityV1():int","claimDraftV1(int,java.lang.String):[B",
            "isCurrentV1(int,java.lang.String):boolean","takeBundleV1(int,java.lang.String,java.lang.String):[B",
            "finishV1(int,java.lang.String):boolean"),descriptors.toSet())
        val wire=UnityNestedWireV1.issue()
        assertEquals(0,UnityNestedJniV1.capabilityV1())
        assertNull(UnityNestedJniV1.claimDraftV1(1,wire.sessionToken))
        assertNull(UnityNestedJniV1.takeBundleV1(1,wire.sessionToken,"inner"))
        assertFalse(UnityNestedJniV1.isCurrentV1(1,wire.sessionToken))
        assertFalse(UnityNestedJniV1.finishV1(1,wire.sessionToken))
        assertThrows(IllegalStateException::class.java){wire.rejectWithoutNativeConsumer()}
    }

    @Test fun rejectedLaunchAndLateCancellationCannotCancelNextRequest() {
        val host=NestedPacketCoordinatorV1<Any>()
        val scope=Any()
        val epoch=host.replaceScan(scope).current
        val first=host.prepare(epoch,scope)!!
        assertThrows(IllegalStateException::class.java) {first.wire.rejectWithoutNativeConsumer()}
        assertTrue(host.cancelPrepare(first))
        val second=host.prepare(epoch,scope)!!
        assertFalse(host.cancelPrepare(first))
        assertFalse(host.finishV1(1,first.wire.sessionToken))
        val next=host.replaceScan(scope).current
        assertNull(host.prepare(epoch,scope))
        assertNull(host.invalidateScan(epoch))
        assertNotNull(host.prepare(next,scope))
        assertFalse(host.cancelPrepare(second))
    }

    @Test fun onlyOriginalArraysInExactOrderMoveOnce() {
        val meta=byteArrayOf(0);val a=byteArrayOf(1);val b=byteArrayOf(2)
        val packet=NestedPacketCursorV1("inner","outer",2.0,meta,a,b)
        assertNull(packet.take("inner"))
        assertSame(meta,packet.claim());assertNull(packet.claim())
        assertNull(packet.take("outer"));assertNull(packet.take("INNER"));assertNull(packet.take(null))
        assertSame(a,packet.take("inner"));assertNull(packet.take("inner"))
        assertSame(b,packet.take("outer"));assertNull(packet.take("outer"))
        assertTrue(packet.transferred)
        packet.discard();assertFalse(packet.transferred)
        assertThrows(IllegalArgumentException::class.java){NestedPacketCursorV1("a","b",2.0,meta,a,a)}
    }

    @Test fun queuedSeekAndFinishedCannotTouchReopenedSameScope() {
        val transport=UnityNestedTransportV1<Any>()
        val scope=Any()
        val scan=transport.replaceScan(scope).current
        val closed=mutableListOf<String>()
        fun slot(owner:UnityNestedTransportV1.Owner<Any>):NestedPacketSlotV1<Any> {
            val p=NestedPacketSlotV1(owner,NestedPacketCursorV1("i","o",2.0,
                byteArrayOf(0),byteArrayOf(1),byteArrayOf(2)))
            val token=owner.wire.sessionToken
            assertNull(p.claim(2,token));assertNull(p.claim(1,null))
            assertNull(p.postSeek(owner,0))
            assertNotNull(p.claim(1,token));assertNull(p.take(1,token+"x","i"))
            assertNotNull(p.take(1,token,"i"));assertNotNull(p.take(1,token,"o"))
            return p
        }
        val a=transport.prepare(scan,scope)!!
        val first=transport.publishTransport(a,scope){closed.add("first")}!!.owner
        assertSame(a.wire,first.wire)
        val old=slot(first)
        val stale=old.postSeek(first,250)!!
        val b=transport.prepare(scan,scope)!!
        val next=transport.publishTransport(b,scope){closed.add("second")}!!
        val fresh=slot(next.owner)
        assertFalse(old.consumeSeek(stale));assertFalse(fresh.consumeSeek(stale))
        assertNull(fresh.postSeek(first,0));assertNull(fresh.postSeek(next.owner,2000))
        val superseded=fresh.postSeek(next.owner,500)!!
        val latest=fresh.postSeek(next.owner,500)!!
        assertFalse(fresh.consumeSeek(superseded));assertTrue(fresh.consumeSeek(latest))
        assertFalse(fresh.consumeSeek(latest))
        assertNull(transport.finish(1,a.wire.sessionToken))
        assertSame(first.handle,next.retired)
        assertTrue(first.handle.releaseRetired());assertFalse(first.handle.releaseRetired())
        assertEquals(listOf("first"),closed)
        assertTrue(transport.accepts(next.owner,scope,1,b.wire.sessionToken))
        assertTrue(transport.finish(1,b.wire.sessionToken)!!.releaseRetired())
        assertEquals(listOf("first","second"),closed)
    }
}
