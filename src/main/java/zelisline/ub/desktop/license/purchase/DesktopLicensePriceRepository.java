package zelisline.ub.desktop.license.purchase;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DesktopLicensePriceRepository extends JpaRepository<DesktopLicensePrice, String> {

    List<DesktopLicensePrice> findByActiveTrueOrderBySortOrderAsc();
}
