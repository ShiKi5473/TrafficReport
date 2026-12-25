package tw.taichung.trafficreport.data.model

enum class VehicleType(val label: String, val portalKeyword: String) {
    PASSENGER_CAR("自用小客車 / 一般汽車", "汽車"),
    ORDINARY_HEAVY_MOTORCYCLE("普通重型機車 (白牌)", "普通重型機車"),
    LARGE_HEAVY_MOTORCYCLE("大型重型機車 (黃/紅牌)", "大型重型機車"),
    LIGHT_MOTORCYCLE("輕型機車 (綠牌)", "輕型機車"),
    COMMERCIAL_CAR("營業小客車 / 計程車", "營業小客車"),
    TRUCK_OR_BUS("大貨車 / 大客車 / 營業車", "大貨車"),
    MICRO_ELECTRIC_TWO_WHEELER("微型電動二輪車", "微型電動二輪車");

    companion object {
        fun fromNameOrDefault(name: String?): VehicleType {
            return entries.firstOrNull { it.name == name } ?: PASSENGER_CAR
        }
    }
}
