package kafka.console

import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import org.apache.kafka.clients.admin._
import org.apache.kafka.common.config.SaslConfigs

import java.util
import java.util.concurrent.TimeUnit
import java.util.Set
import scala.jdk.CollectionConverters.{CollectionHasAsScala, SeqHasAsJava}

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-08-28 11:29:48
 * */
class KafkaConfigConsole(config: KafkaConfig) extends KafkaConsole(config: KafkaConfig) with Logging {

    private val defaultIterations = 4096

    def getUserList(users: util.List[String]): Set[String] = {
        withAdminClient({
            adminClient => adminClient.describeUserScramCredentials(users).all().get().keySet()
        }).asInstanceOf[Set[String]]
    }

    def getUserDetailList(users: util.List[String]): util.Map[String, UserScramCredentialsDescription] = {
        withAdminClient({
            adminClient => adminClient.describeUserScramCredentials(users).all().get()
        }).asInstanceOf[util.Map[String, UserScramCredentialsDescription]]
    }

    def addOrUpdateUser(name: String, pass: String): (Boolean, String) = {
        withAdminClient(adminClient => {
            try {
                val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
                val mechanisms = ContextConfigHolder.CONTEXT_CONFIG.get().getProperties().getProperty(SaslConfigs.SASL_MECHANISM).split(",").toSeq
                val scrams = mechanisms.map(m => new UserScramCredentialUpsertion(name,
                    new ScramCredentialInfo(ScramMechanism.fromMechanismName(m), defaultIterations), pass))
                adminClient.alterUserScramCredentials(scrams.asInstanceOf[Seq[UserScramCredentialAlteration]].asJava).all().get(timeoutMs, TimeUnit.MILLISECONDS)
                (true, "")
            } catch {
                case ex: Exception => log.error("addOrUpdateUser error", ex)
                    (false, ex.getMessage)
            }

        }).asInstanceOf[(Boolean, String)]
    }

    def deleteUser(name: String): (Boolean, String) = {
        withAdminClient(adminClient => {
            try {
                //                adminClient.alterUserScramCredentials(util.Arrays.asList(
                //                    new UserScramCredentialDeletion(name, ScramMechanism.fromMechanismName(config.getSaslMechanism))))
                //                    .all().get(timeoutMs, TimeUnit.MILLISECONDS)
                // all delete
                val userDetail = getUserDetailList(util.Collections.singletonList(name))
                val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
                userDetail.values().asScala.foreach(u => {
                    adminClient.alterUserScramCredentials(u.credentialInfos().asScala.map(s => new UserScramCredentialDeletion(u.name(), s.mechanism())
                        .asInstanceOf[UserScramCredentialAlteration]).toList.asJava)
                        .all().get(timeoutMs, TimeUnit.MILLISECONDS)
                })

                (true, null)
            } catch {
                case ex: Exception => log.error("deleteUser error", ex)
                    (false, ex.getMessage)
            }

        }).asInstanceOf[(Boolean, String)]
    }
}
