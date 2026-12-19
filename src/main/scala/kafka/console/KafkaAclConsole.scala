package kafka.console

import java.util
import java.util.concurrent.TimeUnit
import java.util.{Collections, List, OptionalLong}
import com.xuxd.kafka.console.beans.AclEntry
import com.xuxd.kafka.console.beans.dto.DelegationTokenTarget
import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import com.xuxd.kafka.console.utils.KafkaAdminResults
import org.apache.commons.lang3.StringUtils
import org.apache.kafka.clients.admin.{Admin, CreateAclsOptions, CreateDelegationTokenOptions, DescribeDelegationTokenOptions, DescribeFeaturesOptions, ExpireDelegationTokenOptions, RenewDelegationTokenOptions}
import org.apache.kafka.common.acl._
import org.apache.kafka.common.resource.{ResourcePattern, ResourcePatternFilter, ResourceType}
import org.apache.kafka.common.security.auth.KafkaPrincipal
import org.apache.kafka.common.security.token.delegation.{DelegationToken, TokenInformation}
import org.apache.kafka.server.common.MetadataVersion

import scala.jdk.CollectionConverters.SetHasAsJava

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-08-28 19:53:06
 * */
class KafkaAclConsole(config: KafkaConfig) extends KafkaConsole(config: KafkaConfig) with Logging {

    def describeDelegationTokens(): List[TokenInformation] = withAdminClient { admin =>
        // owners 不指定时查询当前主体可见的令牌，空列表则不会匹配任何令牌。
        val options = withTimeoutMs(new DescribeDelegationTokenOptions())
        val tokens = KafkaAdminResults.await(admin.describeDelegationToken(options).delegationTokens())
        // 查询只返回元数据，HMAC 仅在申请成功时提供。
        tokens.stream().map[TokenInformation](_.tokenInfo()).toList
    }

    def createDelegationToken(options: CreateDelegationTokenOptions): DelegationToken = withAdminClient { admin =>
        KafkaAdminResults.await(admin.createDelegationToken(withTimeoutMs(options)).delegationToken())
    }

    def renewDelegationToken(owner: KafkaPrincipal, target: DelegationTokenTarget,
                             options: RenewDelegationTokenOptions): OptionalLong = withVerifiedToken(owner, target) { (admin, hmac) =>
        val result = admin.renewDelegationToken(hmac, withTimeoutMs(options))
        OptionalLong.of(KafkaAdminResults.await(result.expiryTimestamp()))
    }

    def expireDelegationToken(owner: KafkaPrincipal, target: DelegationTokenTarget,
                              options: ExpireDelegationTokenOptions): OptionalLong = withVerifiedToken(owner, target) { (admin, hmac) =>
        // 重新查询期间剩余时长可能已缩短。Kafka 的延迟失效也能延长期限，提交前再检查一次。
        val delay = options.expiryTimePeriodMs()
        if (delay >= 0 && delay >= target.expiryTimestamp() - System.currentTimeMillis()) {
            OptionalLong.empty()
        } else {
            val result = admin.expireDelegationToken(hmac, withTimeoutMs(options))
            OptionalLong.of(KafkaAdminResults.await(result.expiryTimestamp()))
        }
    }

    private def withVerifiedToken(owner: KafkaPrincipal, target: DelegationTokenTarget)
                                 (change: (Admin, Array[Byte]) => OptionalLong): OptionalLong = withAdminClient { admin =>
        // 在同一连接上复核页面快照，HMAC 仅在此处传给 Kafka。
        val query = withTimeoutMs(new DescribeDelegationTokenOptions().owners(Collections.singletonList(owner)))
        val tokens = KafkaAdminResults.await(admin.describeDelegationToken(query).delegationTokens())
        val matched = tokens.stream().filter { token =>
            val info = token.tokenInfo()
            info.tokenId() == target.tokenId() && info.owner() == owner && info.issueTimestamp() == target.issueTimestamp() &&
                info.expiryTimestamp() == target.expiryTimestamp() && info.maxTimestamp() == target.maxTimestamp()
        }.findFirst()
        if (matched.isEmpty) {
            OptionalLong.empty()
        } else {
            change(admin, matched.get().hmac())
        }
    }

    def getAclList(entry: AclEntry): List[AclBinding] = {

        if (entry == null) {
            withAdminClient(adminClient => adminClient.describeAcls(AclBindingFilter.ANY).values().get()).asInstanceOf[List[AclBinding]]
        } else {
            entry.isNull match {
                case true => withAdminClient(adminClient => adminClient.describeAcls(AclBindingFilter.ANY).values().get()).asInstanceOf[List[AclBinding]]
                case false => {
                    val f = entry.toAclBindingFilter
                    var resourceType: ResourceType = ResourceType.ANY
                    if (f.patternFilter().resourceType() != ResourceType.UNKNOWN) {
                        resourceType = f.patternFilter().resourceType()
                    }

                    var name: String = null
                    if (f.patternFilter().name() != ResourcePattern.WILDCARD_RESOURCE) {
                        name = f.patternFilter().name()
                    }

                    var principal: String = null
                    if (StringUtils.isNotBlank(entry.getPrincipal()) && !KafkaPrincipal.ANONYMOUS.toString.equalsIgnoreCase(f.entryFilter().principal())) {
                        principal = f.entryFilter().principal();
                    }

                    val host: String = if (entry.getHost != null) {
                        f.entryFilter().host()
                    } else {
                        null
                    }
                    val filter = new AclBindingFilter(new ResourcePatternFilter(resourceType, name, f.patternFilter().patternType()),
                        new AccessControlEntryFilter(principal, host, AclOperation.ANY, AclPermissionType.ANY))
                    log.info(filter.toString)
                    withAdminClient(adminClient => adminClient.describeAcls(filter).values().get()).asInstanceOf[List[AclBinding]]
                }
            }
        }
    }

    def checkCidrSupport(): String = withAdminClient(requireCidrSupport)

    private def requireCidrSupport(admin: Admin): String = {
        val metadata = KafkaAdminResults.await(admin.describeFeatures(withTimeoutMs(new DescribeFeaturesOptions())).featureMetadata())
        val version = metadata.finalizedFeatures().get(MetadataVersion.FEATURE_NAME)
        val minimum = MetadataVersion.IBP_4_4_IV1
        val requirement = s"CIDR 主机需要 metadata.version ≥ ${minimum.version()}"
        if (metadata.finalizedFeaturesEpoch().isEmpty || version == null) {
            throw new IllegalArgumentException(s"$requirement，集群未报告生效级别")
        }
        val level = version.maxVersionLevel()
        val current = MetadataVersion.values().find(_.featureLevel() == level)
            .map(_.version()).getOrElse(s"级别 $level")
        if (level < minimum.featureLevel()) {
            throw new IllegalArgumentException(s"$requirement，当前为 $current")
        }
        current
    }

    def addAcl(acls: List[AclBinding]): Unit = withAdminClient { admin =>
        if (acls.stream().anyMatch(_.entry().host().contains("/"))) {
            requireCidrSupport(admin)
        }
        KafkaAdminResults.await(admin.createAcls(acls, withTimeoutMs(new CreateAclsOptions())).all())
    }

    // must param: entry.topic, entry.user
    def addProducerAcl(entry: AclEntry): Unit = {
        // topic
        // user
        val param = entry.toAclBinding

        val binding = new AclBinding(new ResourcePattern(ResourceType.TOPIC, param.pattern().name(), param.pattern().patternType()),
            new AccessControlEntry(param.entry().principal(), param.entry().host(), param.entry().operation(), AclPermissionType.ALLOW))

        addAcl(new util.ArrayList[AclBinding](getAclBindings(binding, Set(AclOperation.CREATE, AclOperation.DESCRIBE, AclOperation.WRITE)).asJava))
    }

    def addConsumerAcl(topicEntry: AclEntry, groupEntry: AclEntry): Unit = {
        // topic
        // group
        // user
        val tp = topicEntry.toAclBinding
        val gp = groupEntry.toAclBinding

        val bindingTopic = new AclBinding(new ResourcePattern(ResourceType.TOPIC, tp.pattern().name(), tp.pattern().patternType()),
            new AccessControlEntry(tp.entry().principal(), tp.entry().host(), tp.entry().operation(), AclPermissionType.ALLOW))

        val bindingGroup = new AclBinding(new ResourcePattern(ResourceType.GROUP, gp.pattern().name(), gp.pattern().patternType()),
            new AccessControlEntry(gp.entry().principal(), gp.entry().host(), gp.entry().operation(), AclPermissionType.ALLOW))

        val acls: Set[AclBinding] = getAclBindings(bindingTopic, Set(AclOperation.READ)) ++ getAclBindings(bindingGroup, Set(AclOperation.READ))

        addAcl(new util.ArrayList[AclBinding](acls.asJava))
    }

    def deleteAcl(entry: AclEntry, allResource: Boolean, allPrincipal: Boolean, allOperation: Boolean): Boolean = {
        withAdminClient(adminClient => {
            try {
                val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
                val result = adminClient.deleteAcls(Collections.singleton(entry.toAclBindingFilter(allResource, allPrincipal, allOperation))).all().get(timeoutMs, TimeUnit.MILLISECONDS)
                log.info("delete acl: {}", result)
                true
            } catch {
                case e: Exception => log.error("addAcl error", e)
                    false
            }
        }).asInstanceOf[Boolean]
    }

    def deleteAcl(filters: util.Collection[AclBindingFilter]): Boolean = {
        withAdminClient(adminClient => {
            try {
                val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
                val result = adminClient.deleteAcls(filters).all().get(timeoutMs, TimeUnit.MILLISECONDS)
                log.info("delete acl: {}", result)
                true
            } catch {
                case e: Exception => log.error("deleteAcl error", e)
                    false
            }
        }).asInstanceOf[Boolean]
    }

    def deleteAcl(entry: AclEntry): Boolean = {
        deleteAcl(Collections.singleton(entry.toAclBindingFilter))
    }

    def deleteUserAcl(entry: AclEntry): Boolean = {
        val filter: AclBindingFilter = entry.toAclBindingFilter
        val delFilter = new AclBindingFilter(new ResourcePatternFilter(ResourceType.ANY, null, filter.patternFilter().patternType()),
            new AccessControlEntryFilter(filter.entryFilter().principal(), null, AclOperation.ANY, AclPermissionType.ANY))

        deleteAcl(Collections.singleton(delFilter))
    }

    def deleteProducerAcl(entry: AclEntry): Boolean = {
        val filter: AclBindingFilter = entry.toAclBindingFilter
        val delFilter = new AclBindingFilter(new ResourcePatternFilter(ResourceType.TOPIC, filter.patternFilter().name(), filter.patternFilter().patternType()),
            new AccessControlEntryFilter(filter.entryFilter().principal(), filter.entryFilter().host(), AclOperation.ANY, AclPermissionType.ANY))

        deleteAcl(getAclFilters(delFilter, Set(AclOperation.CREATE, AclOperation.DESCRIBE, AclOperation.WRITE)).asJava)
    }

    def deleteConsumerAcl(topic: AclEntry, group: AclEntry): Boolean = {
        val (topicFilter, groupFilter) = (topic.toAclBindingFilter(), group.toAclBindingFilter())
        val delTopicFilter = new AclBindingFilter(new ResourcePatternFilter(ResourceType.TOPIC, topicFilter.patternFilter().name(), topicFilter.patternFilter().patternType()),
            new AccessControlEntryFilter(topicFilter.entryFilter().principal(), topicFilter.entryFilter().host(), AclOperation.ANY, AclPermissionType.ANY))
        val delGroupFilter = new AclBindingFilter(new ResourcePatternFilter(ResourceType.GROUP, groupFilter.patternFilter().name(), groupFilter.patternFilter().patternType()),
            new AccessControlEntryFilter(groupFilter.entryFilter().principal(), groupFilter.entryFilter().host(), AclOperation.ANY, AclPermissionType.ANY))

        val filters = getAclFilters(delTopicFilter, Set(AclOperation.READ)) ++ getAclFilters(delGroupFilter, Set(AclOperation.READ))
        deleteAcl(filters.asJava)
    }

    private def getAclBindings(binding: AclBinding, ops: Set[AclOperation]): Set[AclBinding] = {
        for {
            op <- ops
        } yield {
            new AclBinding(new ResourcePattern(binding.pattern().resourceType(), binding.pattern().name(), binding.pattern().patternType()),
                new AccessControlEntry(binding.entry().principal(), binding.entry().host(), op, binding.entry().permissionType()))
        }
    }

    private def getAclFilters(filter: AclBindingFilter, ops: Set[AclOperation]): Set[AclBindingFilter] = {
        ops.map(o => new AclBindingFilter(new ResourcePatternFilter(filter.patternFilter().resourceType(), filter.patternFilter().name(), filter.patternFilter().patternType()),
            new AccessControlEntryFilter(filter.entryFilter().principal(), filter.entryFilter().host(), o, filter.entryFilter().permissionType())))
    }

}
