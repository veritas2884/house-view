package app.houseview.client
import java.time.LocalDate
import org.junit.Test

class LivingHouseTest {
    @Test fun lightingUsesOnlyFiniteSolarReports() {
        check(twilight(Double.NaN)==0f && twilight(null)==0f && twilight(0.0)==1f)
        check(twilight(5.0)==twilight(-5.0) && twilight(51.0)==0f)
    }
    @Test fun seasonsAndNightCrossMidnight() {
        check(listOf("2026-12-31","2027-01-01","2027-01-06").all { festive(LocalDate.parse(it))==1 })
        check(festive(LocalDate.parse("2027-01-07"))==0 && festive(LocalDate.parse("2026-10-31"))==2)
        check(!nightHours(21) && nightHours(22) && nightHours(5) && !nightHours(6))
        check((0..23).map(::greeting).toSet().size==4)
    }
}
