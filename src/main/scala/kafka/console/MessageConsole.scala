package kafka.console

import com.xuxd.kafka.console.beans.MessageFilter
import com.xuxd.kafka.console.beans.enums.FilterType
import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import org.apache.commons.lang3.StringUtils
import org.apache.kafka.clients.admin.{DeleteRecordsOptions, RecordsToDelete}
import org.apache.kafka.clients.consumer.{ConsumerConfig, ConsumerRecord}
import org.apache.kafka.clients.producer.{ProducerRecord, RecordMetadata}
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.header.Header
import org.apache.kafka.common.header.internals.RecordHeader

import java.time.Duration
import java.nio.charset.StandardCharsets
import java.util
import java.util.Properties
import java.util.concurrent.Future
import scala.collection.immutable
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.{CollectionHasAsScala, MapHasAsScala, SeqHasAsJava}

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-11 09:39:40
 * */
class MessageConsole(config: KafkaConfig) extends KafkaConsole(config: KafkaConfig) with Logging {

    def searchBy(partitions: util.Collection[TopicPartition], startTime: Long, endTime: Long,
        maxNums: Int, filter: MessageFilter): (util.List[ConsumerRecord[Array[Byte], Array[Byte]]], Int) = {
        var startOffTable: immutable.Map[TopicPartition, Long] = Map.empty
        var endOffTable: immutable.Map[TopicPartition, Long] = Map.empty
        withAdminClientAndCatchError(admin => {
            val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
            val startTable = KafkaConsole.getLogTimestampOffsets(admin, partitions.asScala.toSeq, startTime, timeoutMs)
            startOffTable = startTable.map(t2 => (t2._1, t2._2.offset())).toMap

            endOffTable = KafkaConsole.getLogTimestampOffsets(admin, partitions.asScala.toSeq, endTime, timeoutMs)
                .map(t2 => (t2._1, t2._2.offset())).toMap
        }, e => {
            log.error("getLogTimestampOffsets error.", e)
            throw new RuntimeException("getLogTimestampOffsets error", e)
        })

        val headerValueBytes = Option(filter.getHeaderValue()).map(_.getBytes(StandardCharsets.UTF_8)).orNull

        def filterMessage(record: ConsumerRecord[Array[Byte], Array[Byte]]): Boolean = {
            filter.getFilterType() match {
                case FilterType.BODY => {
                    val body = filter.getDeserializer().deserialize(record.topic(), record.value())
                    body != null && (if (filter.isContainsValue) {
                        body.asInstanceOf[String].contains(filter.getSearchContent().asInstanceOf[String])
                    } else {
                        body.equals(filter.getSearchContent)
                    })
                }
                case FilterType.HEADER => {
                    if (StringUtils.isNotEmpty(filter.getHeaderKey()) && StringUtils.isNotEmpty(filter.getHeaderValue())) {
                        val iterator = record.headers().headers(filter.getHeaderKey()).iterator()
                        var contains = false
                        while (iterator.hasNext() && !contains) {
                            val next = iterator.next().value()
                            contains = util.Arrays.equals(next, headerValueBytes)
                        }
                        contains
                    } else if (StringUtils.isNotEmpty(filter.getHeaderKey()) && StringUtils.isEmpty(filter.getHeaderValue())) {
                        record.headers().headers(filter.getHeaderKey()).iterator().hasNext()
                    } else {
                        true
                    }
                }
                case FilterType.NONE => true
            }
        }

        var terminate: Boolean = (startOffTable == endOffTable)
        val res = new util.LinkedList[ConsumerRecord[Array[Byte], Array[Byte]]]()
        // 检索的消息条数
        var searchNums = 0
        // 如果最小和最大偏移一致，就结束
        if (!terminate) {

            val arrive = new util.HashSet[TopicPartition](partitions)
            endOffTable.foreach { case (tp, end) =>
                if (startOffTable(tp) >= end) {
                    arrive.remove(tp)
                }
            }
            val props = new Properties()
            props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
            withConsumerAndCatchError(consumer => {
                consumer.assign(partitions)
                for ((tp, off) <- startOffTable) {
                    consumer.seek(tp, off)
                }

                // 终止条件
                // 1.所有查询分区达都到最大偏移的时候
                while (!terminate) {
                    // 达到查询的最大条数
                    if (searchNums >= maxNums) {
                        terminate = true
                    } else {
                        val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
                        val records = consumer.poll(Duration.ofMillis(timeoutMs))

                        if (records.isEmpty) {
                            terminate = true
                        } else {
                            for ((tp, endOff) <- endOffTable) {
                                if (!terminate) {
                                    var recordList = records.records(tp)
                                    if (!recordList.isEmpty) {
                                        val first = recordList.get(0)
                                        if (first.offset() >= endOff) {
                                            arrive.remove(tp)
                                        } else {
                                            searchNums += recordList.size()
                                            //
                                            //                                            (String topic,
                                            //                                                int partition,
                                            //                                                long offset,
                                            //                                                long timestamp,
                                            //                                                TimestampType timestampType,
                                            //                                                Long checksum,
                                            //                                                int serializedKeySize,
                                            //                                                int serializedValueSize,
                                            //                                                K key,
                                            //                                                V value,
                                            //                                                Headers headers,
                                            //                                                Optional<Integer> leaderEpoch)
                                            val nullVList = recordList.asScala.filter(filterMessage(_)).map(record => new ConsumerRecord[Array[Byte], Array[Byte]](record.topic(),
                                                record.partition(),
                                                record.offset(),
                                                record.timestamp(),
                                                record.timestampType(),
//                                                record.checksum(),
                                                record.serializedKeySize(),
                                                record.serializedValueSize(),
                                                record.key(),
                                                null,
                                                record.headers(),
                                                record.leaderEpoch())).toSeq.asJava
                                            res.addAll(nullVList)
                                            if (recordList.get(recordList.size() - 1).offset() >= endOff - 1) {
                                                arrive.remove(tp)
                                            }
                                            if (recordList != null) {
                                                recordList = null
                                            }
                                        }
                                    }
                                    if (arrive.isEmpty) {
                                        terminate = true
                                    }
                                }
                            }
                        }
                    }
                }
            }, e => {
                log.error("searchBy time error.", e)
            })
        }

        (res, searchNums)
    }

    def searchBy(
        tp2o: util.Map[TopicPartition, Long]): util.Map[TopicPartition, ConsumerRecord[Array[Byte], Array[Byte]]] = {
        val props = new Properties()
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
        val res = new util.HashMap[TopicPartition, ConsumerRecord[Array[Byte], Array[Byte]]]()
        withConsumerAndCatchError(consumer => {
            var tpSet = tp2o.keySet()
            val tpSetCopy = new util.HashSet[TopicPartition](tpSet)
            val endOffsets = consumer.endOffsets(tpSet)
            val beginOffsets = consumer.beginningOffsets(tpSet)
            for ((tp, off) <- tp2o.asScala) {
                val endOff = endOffsets.get(tp)
                //                if (endOff <= off) {
                //                    consumer.seek(tp, endOff)
                //                    tpSetCopy.remove(tp)
                //                } else {
                //                    consumer.seek(tp, off)
                //                }
                val beginOff = beginOffsets.get(tp)
                if (off < beginOff || off >= endOff) {
                    tpSetCopy.remove(tp)
                }
            }

            tpSet = tpSetCopy
            consumer.assign(tpSet)
            tpSet.asScala.foreach(tp => {
                consumer.seek(tp, tp2o.get(tp))
            })

            var terminate = tpSet.isEmpty
            while (!terminate) {
                val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
                val records = consumer.poll(Duration.ofMillis(timeoutMs))
                val tps = new util.HashSet(tpSet).asScala
                for (tp <- tps) {
                    if (!res.containsKey(tp)) {
                        val recordList = records.records(tp)
                        if (!recordList.isEmpty) {
                            val record = recordList.get(0)
                            res.put(tp, record)
                            tpSet.remove(tp)
                        }
                    }
                    if (tpSet.isEmpty) {
                        terminate = true
                    }
                }
            }

        }, e => {
            log.error("searchBy offset error.", e)
        })
        res
    }

    def send(topic: String, partition: Int, key: String, value: String, num: Int): Unit = {
        withProducerAndCatchError(producer => {
            val nullKey = if (key != null && key.trim().isEmpty) {
                null
            } else {
                key
            }
            for (a <- 1 to num) {
                val record = if (partition != -1) {
                    new ProducerRecord[String, String](topic, partition, nullKey, value)
                } else {
                    new ProducerRecord[String, String](topic, nullKey, value)
                }
                producer.send(record)
            }
        }, e => log.error("send error.", e))

    }

    def send(topic: String,
             partition: Int,
             key: String,
             value: String,
             num: Int,
             headerKeys: Array[String],
             headerValues: Array[String],
             sync: Boolean): (Boolean, String) = {
        withProducerAndCatchError(producer => {
            val nullKey = if (key != null && key.trim().isEmpty) {
                null
            } else {
                key
            }
            val results = ArrayBuffer.empty[Future[RecordMetadata]]
            for (a <- 1 to num) {
                val record = if (partition != -1) {
                    new ProducerRecord[String, String](topic, partition, nullKey, value)
                } else {
                    new ProducerRecord[String, String](topic, nullKey, value)
                }
                if (!headerKeys.isEmpty && headerKeys.length == headerValues.length) {
                    val headers: Array[Header] = headerKeys.zip(headerValues).map { case (key, value) =>
                        new RecordHeader(key, value.getBytes())
                    }
                    headers.foreach(record.headers().add)
                }
                results += producer.send(record)
            }
            if (sync) {
                results.foreach(_.get())
            }
            (true, "")
        }, e => {
            log.error("send error.", e)
            (false, e.getMessage)
        })

    }.asInstanceOf[(Boolean, String)]

    def sendSync(record: ProducerRecord[Array[Byte], Array[Byte]]): (Boolean, String) = {
        withByteProducerAndCatchError(producer => {
            val metadata = producer.send(record).get()
            (true, metadata.toString())
        }, e => {
            log.error("send error.", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    def delete(recordsToDelete: util.Map[TopicPartition, RecordsToDelete]): (Boolean, String) = {
      withAdminClientAndCatchError(admin => {
        admin.deleteRecords(recordsToDelete, withTimeoutMs(new DeleteRecordsOptions())).all().get()
        (true, "")
      }, e => {
        log.error("delete message error.", e)
        (false, "delete error :" + e.getMessage)
      }).asInstanceOf[(Boolean, String)]
    }
}
