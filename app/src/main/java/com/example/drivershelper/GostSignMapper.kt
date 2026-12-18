package com.example.drivershelper // замените на имя вашего пакета при создании проекта

enum class SignPriority {
    CRITICAL, // Запрещающие и приоритет (красная рамка)
    WARNING,  // Предупреждающие (жёлто-оранжевая рамка)
    INFO      // Предписывающие и информационные (зелёно-синяя рамка)
}

data class RoadSignInfo(
    val code: String,
    val title: String,
    val priority: SignPriority
)

object GostSignMapper {
    private val SIGNS_BY_ID: Map<Int, RoadSignInfo> = mapOf(
        0 to RoadSignInfo("5_19_1", "Пешеходный переход", SignPriority.INFO),
        1 to RoadSignInfo("2_1", "Главная дорога", SignPriority.CRITICAL),
        2 to RoadSignInfo("5_16", "Остановка автобуса", SignPriority.INFO),
        3 to RoadSignInfo("5_15_2", "Направление движения по полосе", SignPriority.INFO),
        4 to RoadSignInfo("3_24", "Ограничение максимальной скорости", SignPriority.CRITICAL),
        5 to RoadSignInfo("2_4", "Уступите дорогу", SignPriority.CRITICAL),
        6 to RoadSignInfo("3_27", "Остановка запрещена", SignPriority.CRITICAL),
        7 to RoadSignInfo("1_23", "Дети", SignPriority.WARNING),
        8 to RoadSignInfo("4_1_1", "Движение прямо", SignPriority.INFO),
        9 to RoadSignInfo("5_20", "Искусственная неровность", SignPriority.WARNING),
        10 to RoadSignInfo("3_20", "Обгон запрещён", SignPriority.CRITICAL),
        11 to RoadSignInfo("5_15_3", "Начало полосы", SignPriority.INFO),
        12 to RoadSignInfo("5_15_1", "Направления движения по полосам", SignPriority.INFO),
        13 to RoadSignInfo("5_15_2_2", "Направление движения по полосе", SignPriority.INFO),
        14 to RoadSignInfo("1_17", "Искусственная неровность (предупр.)", SignPriority.WARNING),
        15 to RoadSignInfo("4_2_3", "Объезд препятствия справа или слева", SignPriority.INFO),
        16 to RoadSignInfo("5_15_5", "Конец полосы", SignPriority.WARNING),
        17 to RoadSignInfo("4_2_1", "Объезд препятствия справа", SignPriority.INFO),
        18 to RoadSignInfo("4_1_4", "Движение прямо или направо", SignPriority.INFO),
        19 to RoadSignInfo("7_3", "Автозаправочная станция", SignPriority.INFO),
        20 to RoadSignInfo("6_4", "Парковка (парковочное место)", SignPriority.INFO),
        21 to RoadSignInfo("6_16", "Стоп-линия", SignPriority.CRITICAL)
    )

    fun getSign(classId: Int): RoadSignInfo {
        return SIGNS_BY_ID[classId] ?: RoadSignInfo(
            code = "unknown_$classId",
            title = "Знак #$classId",
            priority = SignPriority.INFO
        )
    }
}
