package kr.co.gscode.deployment.project.domain

import jakarta.persistence.Column
import jakarta.persistence.Embeddable
import jakarta.persistence.EmbeddedId
import jakarta.persistence.Entity
import jakarta.persistence.FetchType
import jakarta.persistence.JoinColumn
import jakarta.persistence.ManyToOne
import jakarta.persistence.MapsId
import jakarta.persistence.Table
import kr.co.gscode.deployment.datasource.domain.DataSource
import java.io.Serializable
import java.time.OffsetDateTime

/** 앱이 쓰는 데이터 소스입니다(N:N 매핑). */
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
) {
    @EmbeddedId
    var id: AppDataSourceId = AppDataSourceId()

    /** 운영 데이터 접근 권한을 받은 일시입니다. 권한을 받기 전에는 비어 있습니다. */
    @Column(name = "granted_at")
    var grantedAt: OffsetDateTime? = null
}

@Embeddable
data class AppDataSourceId(
    @Column(name = "app_id")
    var appId: Long = 0,
    @Column(name = "data_source_id")
    var dataSourceId: Long = 0,
) : Serializable
