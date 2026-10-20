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

/** 공개 요청에서 쓰겠다고 요청한 데이터 소스입니다(N:N 매핑). 승인자가 승인할 때 제외하면 [excluded]가 true입니다. */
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

    /** 승인자가 승인하면서 제외했는지입니다. 승인 전이거나 승인하지 않은(보완 요청·반려·취소) 요청은 false입니다. */
    @Column(nullable = false)
    var excluded: Boolean = false
}

@Embeddable
data class PublishRequestDataSourceId(
    @Column(name = "publish_request_id")
    var publishRequestId: Long = 0,
    @Column(name = "data_source_id")
    var dataSourceId: Long = 0,
) : Serializable
