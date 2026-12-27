package app.houseview.client

import org.junit.Assert.*
import org.junit.Test

class WallWeatherTest {
    @Test fun theLawnStartsAtTheLastRowAndHasDepth() {
        val input=IntArray(20*6) { 0xff307000.toInt()+it }
        val field=extendLawn(input,20,6,104)
        assertArrayEquals(input.takeLast(20).toIntArray(),field.copyOf(20))
        assertEquals(20*104,field.size)
        assertTrue(field.all { it in input.first()..input.last() })
        assertTrue(field.toList().chunked(20).distinct().size>60)
        assertArrayEquals(field,extendLawn(input,20,6,104))
        assertArrayEquals(IntArray(60){-1},extendLawn(intArrayOf(-1),1,1,60))
    }

    @Test fun precipitationRequiresCurrentMatchingConditions() {
        fun sky(name:String)=wallWeather(name,false,emptyList())
        assertEquals(Sky.Still,sky("Weather unavailable").sky)
        assertEquals(Sky.Still,sky("").sky)
        assertEquals(Sky.Clear,sky("Clear night").sky)
        assertEquals(Sky.Cloud,sky("Partlycloudy").sky)
        assertEquals(Sky.Wind,sky("Windy variant").sky)
        assertEquals(Sky.Fog,sky("Fog").sky)
        assertFalse(sky("Lightning").wet)
        assertEquals(Sky.Snow,sky("Snowy rainy").sky)
        assertEquals(Sky.Rain,sky("Lightning-rainy").sky)
        assertTrue(sky("Pouring").heavy)
        assertFalse(sky("Rainy").heavy)
        assertNotEquals(sky("Clear").light,wallWeather("Sunny",true,emptyList()).light)
    }

    @Test fun projectedWindIsFiniteAndContactCancelsDrift() {
        fun slope(dx:Float,dy:Float)=wallWeather("Rainy",true,
            listOf(Track(0f,0f,dx,dy,1f,.2f,1f))).wind
        assertEquals(0f,slope(1f,0f),0f)
        assertEquals(0f,slope(Float.NaN,1f),0f)
        assertEquals(-.48f,slope(-1f,.02f),.001f)
        assertTrue(slope(.02f,.25f)>0f)
        for(wind in listOf(-.48f,0f,.48f)) {
            assertEquals(138f,fallX(138f,99f,wind,8f,1f),0f)
            assertEquals(138f-99f*wind,fallX(138f,99f,wind,0f,0f),0f)
        }
        assertEquals(0f,splashRise(0f,6f),0f)
        assertEquals(6f,splashRise(.5f,6f),0f)
        assertEquals(0f,splashRise(1f,6f),0f)
    }

    @Test fun multiWeekUptimePreservesSubSecondMotion() {
        val weeks=28L*86_400_000L
        assertEquals(wallSeconds(6520),wallSeconds(weeks+6520),0f)
        assertTrue(wallSeconds(weeks-56)<wallSeconds(weeks-16))
        assertEquals(0f,wallSeconds(weeks),0f)
    }

    @Test fun aPassReachesAllRowsInOrderThenRestsAndRepeats() {
        val peaks=listOf(0f,.26f,.4f,.52f,.7f,.9f,1f).map { y ->
            val time=(0..150).maxBy { weatherFront(it/10f,y) }/10f
            assertTrue(weatherFront(time,y)>.99f)
            assertTrue(edgeLight(.5f,y,time)>.97f)
            assertEquals(0f,weatherFront(38f,y),0f)
            assertEquals(weatherFront(time,y),weatherFront(time+54f,y),.0001f)
            time
        }
        assertTrue(peaks.zipWithNext().all { (a,b) -> a<b })
    }
}
