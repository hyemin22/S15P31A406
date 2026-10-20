package kr.co.gscode.deployment.publish.domain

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

/** 공개 요청에서 쓰겠다고 요청한 데이터 소스입니다(N:N 매핑). 승인하면 요청한 데이터 소스 전부가 앱에 반영됩니다. */
@Entity
@Table(name = "publish_request_data_source")
class PublishRequestDataSource(
    @MapsId("publishRequestId")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "publish_request_id")
    val publishRequest: PublishRequest,
    @MapsId("dataSourceId")
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "data_source_id")
    val dataSource: DataSource,
) {
    @EmbeddedId
    var id: PublishRequestDataSourceId = PublishRequestDataSourceId()
}

@Embeddable
data class PublishRequestDataSourceId(
    @Column(name = "publish_request_id")
    var publishRequestId: Long = 0,
    @Column(name = "data_source_id")
    var dataSourceId: Long = 0,
) : Serializable
