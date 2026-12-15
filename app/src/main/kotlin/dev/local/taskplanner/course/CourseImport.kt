package dev.local.taskplanner.course

import jxl.Workbook
import java.io.ByteArrayOutputStream
import java.io.InputStream

private val sectionLabel = Regex("""第\s*([1-6])\s*大?节""")
private val hours = Regex("""(\d{1,2})[:：](\d{2})\s*[-~～—–至]\s*(\d{1,2})[:：](\d{2})""")
internal const val CHECK_IMPORT = "请核对导入信息"

// Only the final, balanced parenthesis group can be metadata.
internal fun readCourseLine(line:String, day:Int, section:Int):Course {
    fun fallback() = Course(name=line,weekday=day,section=section,source="$day/$section/$line/全周",
        details=if('；' in line || ';' in line) "$CHECK_IMPORT · 暂按全周，原文：$line" else "")
    if(line.lastOrNull() !in listOf(')', '）')) return fallback()
    var depth=0
    var opening=-1
    for(i in line.indices.reversed()) {
        when(line[i]) {
            ')','）' -> depth++
            '(','（' -> if(--depth==0) { opening=i; break }
        }
    }
    if(opening<=0) return fallback()
    val name=line.take(opening).trim()
    val fields=line.substring(opening+1,line.lastIndex).split('；',';').map { it.trim() }
    if(name.isEmpty() || fields.size !in 2..4) return fallback()
    val timeIndex=if(fields.size==4) 2 else if(fields.size==2 || '周' in fields[1] || hours.containsMatchIn(fields[1])) 1 else 2
    val raw=fields[timeIndex]
    val clock=hours.find(raw)
    val weekText=hours.replace(raw,"").trim(' ','，',',','（','）','(',')')
    val weeks=if(weekText.isEmpty() && clock!=null) "全周" else weekText
    if('周' !in weeks || runCatching { parseWeeks(weeks) }.isFailure) return fallback()
    val times=clock?.groupValues?.drop(1)?.map { it.toInt() }
    fun time(i:Int)=if(times==null) "" else java.time.LocalTime.of(times[i],times[i+1]).toString()
    val start=runCatching { time(0) }.getOrNull() ?: return fallback()
    val end=runCatching { time(2) }.getOrNull() ?: return fallback()
    if(clock!=null && end<=start) return fallback()
    return Course(name=name,weekday=day,section=section,weeks=weeks,details=fields.first(),
        location=fields.getOrNull(timeIndex+1).orEmpty(),customStart=start,customEnd=end,
        source="$day/$section/$name/$weeks"+if(clock==null) "" else "/$start-$end")
}

internal fun importTimetable(input: InputStream): List<Course> {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        require(bytes.size() + read <= 4 * 1024 * 1024) { "课表文件超过 4 MB" }
        bytes.write(buffer, 0, read)
    }
    val workbook = Workbook.getWorkbook(bytes.toByteArray().inputStream())
    try {
        for (sheet in workbook.sheets) {
            val header = (0 until minOf(30, sheet.rows)).firstOrNull { row ->
                sheet.getRow(row).any { it.contents.trim() == "星期一" }
            } ?: continue
            val columns = sheet.getRow(header).mapNotNull { cell ->
                val day = weekdays.indexOf(cell.contents.trim()) + 1
                if (day == 0) null else cell.column to day
            }
            val courses = mutableListOf<Course>()
            for (row in header + 1 until sheet.rows) {
                val label = sheet.getRow(row).firstOrNull { it.column < columns.first().first && sectionLabel.containsMatchIn(it.contents) }
                    ?: continue
                val section = sectionLabel.find(label.contents)!!.groupValues[1].toInt()
                if (section !in sections) continue
                for ((column, day) in columns) {
                    val text = sheet.getCell(column, row).contents
                    for (line in text.lines().map { it.trim() }.filter { it.isNotEmpty() }) {
                        courses += readCourseLine(line,day,section)
                    }
                }
            }
            if (courses.isNotEmpty()) return Timetable().importCourses(courses).courses
        }
        throw IllegalArgumentException("未找到课程，请选择含星期和节次的横向 XLS 课表")
    } finally {
        workbook.close()
    }
}

