package kr.co.gscode.management.app.domain

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.MapsId
import jakarta.persistence.Table
import kr.co.gscode.management.datasource.domain.DataSource
import java.io.Serializable
import java.time.OffsetDateTime

/** 앱이 쓰는 데이터 소스입니다(N:N 매핑). 행은 배포 플랫폼이 만들고, 운영 관리는 권한 회수·재부여 때 `grantedAt`만 바꿉니다. */
@Entity
@Table(name = "app_data_source")
class AppDataSource(
    @MapsId("appId")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "app_id")
    val app: App,
    @MapsId("dataSourceId")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "data_source_id")
    val dataSource: DataSource,
    grantedAt: OffsetDateTime? = null,
) {
    @EmbeddedId
    var id: AppDataSourceId = AppDataSourceId()
        protected set

    /** 운영 데이터 접근 권한을 받은 일시입니다. 권한이 없으면(받기 전, 회수 후) 비어 있습니다. */
    @Column(name = "granted_at")
    var grantedAt: OffsetDateTime? = grantedAt
        protected set
}

/** `app_data_source`의 복합 키입니다. 키 비교에 `equals`·`hashCode`가 필요해 `data class`로 둡니다. */
@Embeddable
data class AppDataSourceId(
    @Column(name = "app_id")
    var appId: Long = 0,
    @Column(name = "data_source_id")
    var dataSourceId: Long = 0,
) : Serializable
