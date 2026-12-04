package studio.unwritten.core.visual

/** Stylised low-poly world outlines (lon, lat) for documentary map graphics — intentionally simplified. */
object MapData {
    private fun p(vararg v: Int): List<Pair<Float, Float>> = v.toList().chunked(2).map { it[0].toFloat() to it[1].toFloat() }

    val continents: List<List<Pair<Float, Float>>> = listOf(
        p(-168,66,-162,70,-150,71,-140,70,-128,70,-115,68,-100,68,-90,69,-82,69,-78,62,-68,62,-64,60,-60,55,-56,52,-60,47,-66,45,-70,42,-74,40,-76,35,-81,31,-80,26,-82,27,-84,30,-90,29,-95,29,-97,26,-97,22,-94,18,-90,21,-87,21,-88,16,-84,15,-83,10,-79,9,-80,8,-85,11,-92,15,-96,16,-105,20,-106,23,-110,24,-112,29,-115,30,-117,33,-121,35,-124,40,-124,46,-125,49,-130,54,-135,58,-140,60,-148,60,-155,58,-162,58,-165,62),
        p(-73,78,-60,82,-35,83,-20,80,-18,75,-22,70,-30,68,-40,65,-45,60,-50,63,-53,67,-58,73,-66,76),
        p(-77,8,-72,12,-63,11,-60,8,-52,5,-50,0,-44,-2,-35,-5,-35,-9,-39,-15,-41,-22,-48,-26,-53,-33,-58,-38,-62,-39,-65,-42,-66,-47,-69,-51,-68,-55,-73,-53,-75,-48,-73,-40,-71,-30,-70,-18,-76,-14,-81,-6,-80,-1,-78,2),
        p(-9,43,-9,39,-6,36,-2,37,0,39,3,42,3,43,6,43,9,44,12,42,16,38,18,40,13,45,19,42,23,37,26,40,29,41,28,45,30,46,36,47,40,47,40,55,30,60,30,70,24,71,15,69,10,63,5,61,5,58,8,57,10,59,12,56,18,59,18,63,22,65,25,65,28,60,22,58,21,55,14,54,9,54,8,55,5,53,2,51,-2,48,-5,48,-1,46,-2,43),
        p(-5,50,1,51,2,53,0,54,-2,56,-2,58,-5,59,-6,57,-5,55,-3,54,-5,52),
        p(-10,52,-6,52,-6,55,-8,55,-10,54),
        p(-17,21,-13,28,-9,32,-6,36,0,36,10,37,11,33,20,31,25,32,32,31,34,28,37,22,43,12,51,12,51,10,44,1,40,-5,40,-11,35,-17,35,-24,32,-29,27,-34,20,-35,18,-31,15,-27,12,-18,13,-12,12,-5,9,-1,10,3,6,4,1,6,-4,5,-8,4,-13,8,-17,13),
        p(44,-25,47,-25,50,-15,49,-12,44,-17),
        p(27,37,36,36,35,32,34,28,39,21,43,13,52,16,59,22,56,26,50,30,48,30,57,26,62,25,67,24,73,20,77,8,80,13,80,16,87,22,92,22,94,17,98,16,98,8,101,3,104,1,103,8,100,13,105,9,109,12,108,17,106,20,110,21,117,23,121,28,122,31,120,35,122,37,119,39,121,41,126,38,127,35,129,35,130,43,135,44,141,48,141,53,137,54,141,59,150,59,156,57,163,60,170,60,180,66,180,70,160,70,150,72,140,72,130,71,120,73,110,76,100,78,90,75,80,73,70,73,66,70,55,68,45,68,40,66,32,70,30,60,40,55,40,47,36,47,30,46,29,41),
        p(130,31,132,34,135,34,140,35,141,38,142,41,141,43,145,44,142,45,140,42,139,38,136,36,132,35,130,33),
        p(95,5,98,4,104,-2,106,-6,102,-5,97,0),
        p(109,1,110,-3,116,-4,119,1,117,7,113,4),
        p(131,-1,138,-2,147,-6,150,-10,142,-9,138,-8),
        p(114,-22,114,-26,115,-34,118,-35,124,-34,129,-32,135,-34,138,-35,141,-38,147,-39,150,-37,153,-32,153,-25,146,-19,145,-15,142,-11,141,-17,136,-12,132,-11,129,-15,126,-14,122,-18),
        p(172,-35,175,-37,178,-38,175,-41,171,-44,167,-46,170,-43,174,-39),
    )

    /** Approximate coordinates of places commonly referenced in business documentaries. */
    val places: Map<String, Pair<Float, Float>> = mapOf(
        "new york" to (-74f to 40.7f), "washington" to (-77f to 38.9f), "houston" to (-95.4f to 29.8f), "san francisco" to (-122.4f to 37.8f),
        "los angeles" to (-118.2f to 34f), "seattle" to (-122.3f to 47.6f), "chicago" to (-87.6f to 41.9f), "boston" to (-71f to 42.4f),
        "miami" to (-80.2f to 25.8f), "toronto" to (-79.4f to 43.7f), "mexico city" to (-99.1f to 19.4f), "são paulo" to (-46.6f to -23.5f),
        "sao paulo" to (-46.6f to -23.5f), "buenos aires" to (-58.4f to -34.6f), "london" to (-0.1f to 51.5f), "paris" to (2.35f to 48.9f),
        "berlin" to (13.4f to 52.5f), "frankfurt" to (8.7f to 50.1f), "munich" to (11.6f to 48.1f), "münchen" to (11.6f to 48.1f), "madrid" to (-3.7f to 40.4f),
        "barcelona" to (2.2f to 41.4f), "zurich" to (8.5f to 47.4f), "geneva" to (6.1f to 46.2f), "amsterdam" to (4.9f to 52.4f), "brussels" to (4.35f to 50.85f),
        "dublin" to (-6.3f to 53.3f), "luxembourg" to (6.1f to 49.6f), "milan" to (9.2f to 45.5f), "rome" to (12.5f to 41.9f), "stockholm" to (18.1f to 59.3f),
        "moscow" to (37.6f to 55.8f), "istanbul" to (29f to 41f), "dubai" to (55.3f to 25.2f), "riyadh" to (46.7f to 24.7f), "tel aviv" to (34.8f to 32.1f),
        "cairo" to (31.2f to 30f), "lagos" to (3.4f to 6.5f), "johannesburg" to (28f to -26.2f), "nairobi" to (36.8f to -1.3f), "mumbai" to (72.9f to 19.1f),
        "new delhi" to (77.2f to 28.6f), "bangalore" to (77.6f to 13f), "singapore" to (103.8f to 1.35f), "hong kong" to (114.2f to 22.3f),
        "shanghai" to (121.5f to 31.2f), "beijing" to (116.4f to 39.9f), "shenzhen" to (114.1f to 22.5f), "tokyo" to (139.7f to 35.7f), "seoul" to (127f to 37.6f),
        "taipei" to (121.5f to 25f), "sydney" to (151.2f to -33.9f), "melbourne" to (145f to -37.8f), "cayman islands" to (-81.3f to 19.3f), "bermuda" to (-64.8f to 32.3f),
        "panama" to (-79.5f to 9f), "delaware" to (-75.5f to 39f), "omaha" to (-96f to 41.3f), "cupertino" to (-122f to 37.3f), "redmond" to (-122.1f to 47.7f),
        "detroit" to (-83f to 42.3f), "atlanta" to (-84.4f to 33.7f), "dallas" to (-96.8f to 32.8f), "omaha, nebraska" to (-96f to 41.3f), "california" to (-119.5f to 37f),
        "texas" to (-99f to 31.5f), "united states" to (-98f to 39f), "usa" to (-98f to 39f), "china" to (104f to 35f), "germany" to (10.4f to 51.2f), "spain" to (-3.7f to 40.2f),
        "united kingdom" to (-2f to 54f), "uk" to (-2f to 54f), "japan" to (138f to 36f), "india" to (78f to 22f), "brazil" to (-51f to -10f), "russia" to (90f to 60f),
        "france" to (2.5f to 46.5f), "switzerland" to (8.2f to 46.8f), "ireland" to (-8f to 53.4f), "netherlands" to (5.3f to 52.1f), "italy" to (12.5f to 42.8f),
        "canada" to (-106f to 56f), "mexico" to (-102f to 23.6f), "australia" to (134f to -25f), "south korea" to (127.8f to 36.5f), "saudi arabia" to (45f to 24f),
        "israel" to (35f to 31f), "south africa" to (24f to -29f), "nigeria" to (8f to 9.6f), "argentina" to (-64f to -34f), "taiwan" to (121f to 23.7f), "india " to (78f to 22f),
        "europe" to (10f to 50f), "asia" to (100f to 35f), "africa" to (20f to 5f), "latin america" to (-60f to -10f),
    )

    fun lookup(name: String): Pair<Float, Float>? = places[name.lowercase().trim()] ?: places.entries.firstOrNull { name.lowercase().contains(it.key) }?.value
}
