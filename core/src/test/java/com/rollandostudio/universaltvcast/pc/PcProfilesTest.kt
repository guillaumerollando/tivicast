package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Profiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcProfilesTest {
    private fun byId(json: String) = JSONArray(json).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.associateBy { it.getString("id") }

    @Test fun requestCarriesTheWholeListAndTheChosenProfile() {
        val o = PcProfiles.request("""[{"id":"a","name":"Léa","age":10,"gone":false,"at":5},{"id":"b","name":"Tom","age":-1,"gone":true}]""", "a")
        assertEquals("a", o.getString("current"))
        assertEquals(2, o.getJSONArray("profiles").length())
        assertTrue(o.getJSONArray("profiles").getJSONObject(1).getBoolean("gone"))
        // Une liste illisible n'empêche pas l'échange : vide.
        assertEquals(0, PcProfiles.request("pas du json", "").getJSONArray("profiles").length())
    }

    @Test fun mergedListFromThePc() {
        val reply = JSONObject("""{"profiles":[{"id":"pc1","name":"Mamie","age":-1,"color":4283215696,"at":9}],"profile":"pc1"}""")
        assertEquals("pc1", byId(PcProfiles.merged(reply)!!).keys.single())
        assertNull(PcProfiles.merged(JSONObject("{}")))
    }

    /** Un PC d'avant les profils ne reçoit que l'historique du profil de départ (sinon il le mêlerait au sien). */
    @Test fun otherProfilesOnlyWithAPcThatKnowsProfiles() {
        assertTrue(PcProfiles.canShareHistory(Profiles.MAIN, false))
        assertFalse(PcProfiles.canShareHistory("lea12345", false))
        assertTrue(PcProfiles.canShareHistory("lea12345", true))
    }

    /** Le téléphone et le PC changent tous deux la liste : le changement le plus récent gagne, la suppression partout. */
    @Test fun newestChangeWinsBetweenPhoneAndPc() {
        val phone = """[{"id":"a","name":"Léa","age":10,"at":100},{"id":"b","name":"Tom","age":-1,"at":100},{"id":"c","name":"Zoé","age":6,"at":50}]"""
        val pc = """[{"id":"a","name":"Léa (vieux)","age":6,"at":90},{"id":"b","name":"Tom","age":-1,"gone":true,"at":10},{"id":"c","name":"Zoé","age":12,"at":60},{"id":"d","name":"Max","age":16,"at":1}]"""
        val m = byId(Profiles.mergeJson(phone, pc))
        assertEquals("Léa", m.getValue("a").getString("name")); assertEquals(10, m.getValue("a").getInt("age"))
        assertTrue(m.getValue("b").getBoolean("gone"))
        assertEquals(12, m.getValue("c").getInt("age"))
        assertEquals(16, m.getValue("d").getInt("age"))
        // Listes d'avant la date (télé, ancienne version) : comme avant, celle reçue l'emporte.
        assertEquals("Télé", byId(Profiles.mergeJson("""[{"id":"x","name":"Tel","age":-1}]""", """[{"id":"x","name":"Télé","age":-1}]""")).getValue("x").getString("name"))
        // La date part avec la liste (recopiée sur la télé et donnée au PC).
        assertEquals(100L, m.getValue("a").getLong("at"))
    }

    /** Le profil de départ part avec la liste ; illisible, il ne bloque pas l'échange. */
    @Test fun requestCarriesTheMainProfile() {
        val o = PcProfiles.request("[]", "", Profiles.writeMain(Profiles.Profile(Profiles.MAIN, "Papa", 12, 0xFF81C784, at = 7)))
        val m = o.getJSONObject("main")
        assertEquals("Papa", m.getString("name")); assertEquals(12, m.getInt("age")); assertEquals(7L, m.getLong("at"))
        assertFalse(PcProfiles.request("[]", "", "pas du json").has("main"))
        assertFalse(PcProfiles.request("[]", "").has("main"))
        val back = Profiles.readMain(PcProfiles.main(JSONObject().put("main", m)))
        assertEquals("Papa", back.name); assertEquals(12, back.maxAge); assertEquals(Profiles.MAIN, back.id)
        assertNull(PcProfiles.main(JSONObject("{}")))
        // Absent ou illisible : le profil de départ tel qu'à l'origine (sans nom, adulte, couleur de l'appli).
        assertEquals(Profiles.readMain(null), Profiles.readMain("{"))
        assertNull(Profiles.readMain(null).maxAge); assertEquals(0L, Profiles.readMain(null).color)
    }

    /** Le PC demande à ce téléphone de passer sur un profil : seulement un profil connu ici, et pas celui où il est déjà. */
    @Test fun switchAskedByThePc() {
        val known = setOf("lea12345", "tom12345")
        assertEquals("tom12345", PcProfiles.switchTo(JSONObject("""{"switch":"tom12345"}"""), "lea12345", known))
        assertEquals(Profiles.MAIN, PcProfiles.switchTo(JSONObject("""{"switch":""}"""), "lea12345", known))
        assertNull(PcProfiles.switchTo(JSONObject("""{"switch":"tom12345"}"""), "tom12345", known))
        assertNull(PcProfiles.switchTo(JSONObject("""{"switch":"inconnu1"}"""), "lea12345", known))
        assertNull(PcProfiles.switchTo(JSONObject("""{"profile":"lea12345"}"""), "lea12345", known))
    }
}
