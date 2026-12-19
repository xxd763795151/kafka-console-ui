package kafka.console

import com.xuxd.kafka.console.beans.enums.FilterType
import com.xuxd.kafka.console.beans.vo.ConsumerRecordVO
import com.xuxd.kafka.console.beans.{MessageFilter, MessageSearchLimits, MessageSearchResult}
import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import com.xuxd.kafka.console.utils.KafkaAdminResults
import org.apache.commons.lang3.StringUtils
import org.apache.kafka.clients.admin.{Admin, DeleteRecordsOptions, ListOffsetsOptions, OffsetSpec, RecordsToDelete}
import org.apache.kafka.clients.consumer.{ConsumerConfig, ConsumerRecord}
import org.apache.kafka.clients.producer.{ProducerRecord, RecordMetadata}
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.{InterruptException, LeaderNotAvailableException, NotLeaderOrFollowerException, TimeoutException => KafkaTimeoutException, UnknownTopicOrPartitionException}
import org.apache.kafka.common.header.Header
import org.apache.kafka.common.header.internals.RecordHeader
import org.apache.kafka.common.requests.ListOffsetsResponse

import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util
import java.util.concurrent.{CompletionException, ExecutionException, Future, TimeUnit, TimeoutException => JavaTimeoutException}
import java.util.{Collections, Properties}
import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.{CollectionHasAsScala, MapHasAsJava, SeqHasAsJava}

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-11 09:39:40
 * */
class MessageConsole(config: KafkaConfig) extends KafkaConsole(config: KafkaConfig) with Logging {

    private val DEFAULT_FETCH_MAX_BYTES = 10 * 1024 * 1024

    def searchBy(partitions: util.Collection[TopicPartition], startTime: Long, endTime: Long,
        limits: MessageSearchLimits, filter: MessageFilter): MessageSearchResult = {
        val result = new MessageSearchResult()
        if (partitions == null || partitions.isEmpty) {
            return result
        }

        val orderedPartitions = partitions.asScala.toSeq.sortBy(tp => (tp.topic(), tp.partition()))
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1L, limits.timeoutMs()))
        val startOffTable = mutable.LinkedHashMap.empty[TopicPartition, Long]
        val endOffTable = mutable.LinkedHashMap.empty[TopicPartition, Long]
        val failedPartitions = mutable.LinkedHashMap.empty[TopicPartition, String]
        var offsetPhaseFatalError: Option[String] = None

        withAdminClientAndCatchError(admin => {
            val startResolved = resolveTimestampOffsets(admin, orderedPartitions, startTime, deadlineNanos, failedPartitions)
            startOffTable ++= startResolved

            val healthyForEnd = orderedPartitions.filter(startResolved.contains)
            if (healthyForEnd.nonEmpty) {
                val endResolved = resolveTimestampOffsets(admin, healthyForEnd, endTime, deadlineNanos, failedPartitions)
                endOffTable ++= endResolved
            }
        }, e => {
            log.error("searchBy time resolve offsets failed: {}", e.getClass.getSimpleName)
            if (isInterrupt(e)) {
                Thread.currentThread().interrupt()
            }
            offsetPhaseFatalError = Some(sanitizeError(e))
        })

        if (offsetPhaseFatalError.isDefined) {
            result.setFailed(true)
            result.setErrorMessage(offsetPhaseFatalError.get)
            return result
        }

        if (failedPartitions.nonEmpty) {
            failedPartitions.foreach { case (tp, reason) =>
                result.getFailedPartitions.add(new MessageSearchResult.FailedPartition(tp.partition(), reason))
            }
        }

        val healthyPartitions = orderedPartitions.filter(tp => startOffTable.contains(tp) && endOffTable.contains(tp))
        if (healthyPartitions.isEmpty) {
            result.setFailed(true)
            val summary = failedPartitions.values.headOption.getOrElse("查询分区位点失败")
            result.setErrorMessage(summary)
            return result
        }

        if (failedPartitions.nonEmpty) {
            result.addTruncationReason(MessageSearchResult.REASON_PARTIAL_PARTITION_FAILURE)
        }

        val activePartitions = healthyPartitions.filter(tp => startOffTable(tp) < endOffTable(tp))
        if (activePartitions.isEmpty) {
            return result
        }

        if (remainingNanos(deadlineNanos) <= 0L) {
            result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
            return result
        }

        val headerValueBytes = Option(filter).flatMap(f => Option(f.getHeaderValue)).map(_.getBytes(StandardCharsets.UTF_8)).orNull

        def filterMessage(record: ConsumerRecord[Array[Byte], Array[Byte]]): Boolean = {
            if (filter == null) {
                return true
            }
            filter.getFilterType match {
                case FilterType.BODY =>
                    try {
                        val body = filter.getDeserializer.deserialize(record.topic(), record.value())
                        body != null && (if (filter.isContainsValue) {
                            body.asInstanceOf[String].contains(filter.getSearchContent.asInstanceOf[String])
                        } else {
                            body.equals(filter.getSearchContent)
                        })
                    } catch {
                        case _: RuntimeException => false
                    }
                case FilterType.HEADER =>
                    if (StringUtils.isNotEmpty(filter.getHeaderKey) && StringUtils.isNotEmpty(filter.getHeaderValue)) {
                        val iterator = record.headers().headers(filter.getHeaderKey).iterator()
                        var contains = false
                        while (iterator.hasNext && !contains) {
                            val next = iterator.next().value()
                            contains = util.Arrays.equals(next, headerValueBytes)
                        }
                        contains
                    } else if (StringUtils.isNotEmpty(filter.getHeaderKey) && StringUtils.isEmpty(filter.getHeaderValue)) {
                        record.headers().headers(filter.getHeaderKey).iterator().hasNext
                    } else {
                        true
                    }
                case _ => true
            }
        }

        val res = new util.ArrayList[ConsumerRecordVO]()
        var searchNums = 0
        var accumulatedBytes = 0L

        val props = new Properties()
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, String.valueOf(Math.min(500, Math.max(1, limits.scanLimit()))))
        props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, String.valueOf(Math.max(1000L, remainingMillis(deadlineNanos))))
        val currentContext = ContextConfigHolder.CONTEXT_CONFIG.get()
        if (currentContext == null || currentContext.getProperties == null ||
            !currentContext.getProperties.containsKey(ConsumerConfig.FETCH_MAX_BYTES_CONFIG)) {
            props.put(ConsumerConfig.FETCH_MAX_BYTES_CONFIG, String.valueOf(DEFAULT_FETCH_MAX_BYTES))
        }

        withConsumerAndCatchError(consumer => {
            val activeJava = activePartitions.asJava
            consumer.assign(activeJava)
            activePartitions.foreach(tp => consumer.seek(tp, startOffTable(tp)))

            val arrive = new util.LinkedHashSet[TopicPartition](activeJava)
            var terminate = false
            var consecutiveEmptyPolls = 0

            while (!terminate && !arrive.isEmpty) {
                if (Thread.currentThread().isInterrupted) {
                    throw new InterruptException("Message search interrupted")
                }
                if (searchNums >= limits.scanLimit()) {
                    result.addTruncationReason(MessageSearchResult.REASON_SCAN_LIMIT)
                    terminate = true
                } else {
                    val leftNanos = remainingNanos(deadlineNanos)
                    if (leftNanos <= 0L) {
                        result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
                        terminate = true
                    } else {
                        val records = consumer.poll(Duration.ofNanos(leftNanos))
                        if (records.isEmpty) {
                            val advanced = advanceCompletedPartitions(consumer, arrive, endOffTable, records.nextOffsets())
                            if (arrive.isEmpty) {
                                terminate = true
                            } else if (remainingNanos(deadlineNanos) <= 0L) {
                                result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
                                terminate = true
                            } else if (advanced) {
                                consecutiveEmptyPolls = 0
                            } else {
                                consecutiveEmptyPolls += 1
                                if (consecutiveEmptyPolls >= 2) {
                                    result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
                                    terminate = true
                                }
                            }
                        } else {
                            consecutiveEmptyPolls = 0
                            val snapshot = new util.ArrayList[TopicPartition](arrive)
                            var pIdx = 0
                            while (pIdx < snapshot.size() && !terminate) {
                                val tp = snapshot.get(pIdx)
                                pIdx += 1
                                val endOff = endOffTable(tp)
                                val recordList = records.records(tp)
                                val batchSize = recordList.size()
                                var idx = 0
                                var partitionDone = false

                                while (idx < batchSize && !terminate && !partitionDone) {
                                    val record = recordList.get(idx)
                                    idx += 1
                                    if (record.offset() >= endOff) {
                                        partitionDone = true
                                    } else if (searchNums >= limits.scanLimit()) {
                                        result.addTruncationReason(MessageSearchResult.REASON_SCAN_LIMIT)
                                        terminate = true
                                    } else if (remainingNanos(deadlineNanos) <= 0L) {
                                        result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
                                        terminate = true
                                    } else {
                                        searchNums += 1
                                        if (record.timestamp() <= endTime && filterMessage(record)) {
                                            if (res.size() >= limits.returnLimit()) {
                                                result.addTruncationReason(MessageSearchResult.REASON_RETURN_LIMIT)
                                                terminate = true
                                            } else {
                                                val summary = ConsumerRecordVO.fromConsumerRecord(record, limits.keyPreviewMaxBytes())
                                                val entryBytes = summary.estimatedSummaryBytes()
                                                if (accumulatedBytes + entryBytes > limits.maxListBytes()) {
                                                    result.addTruncationReason(MessageSearchResult.REASON_BYTE_LIMIT)
                                                    terminate = true
                                                } else {
                                                    res.add(summary)
                                                    accumulatedBytes += entryBytes
                                                }
                                            }
                                        }
                                        if (!terminate && record.offset() >= endOff - 1) {
                                            partitionDone = true
                                        }
                                        if (!terminate && !partitionDone && idx == batchSize &&
                                            Option(records.nextOffsets().get(tp)).exists(_.offset() >= endOff)) {
                                            partitionDone = true
                                        }
                                        if (!terminate && (searchNums >= limits.scanLimit() || res.size() >= limits.returnLimit())) {
                                            val hasMoreInCurrent = !partitionDone
                                            val hasOtherPartitions = arrive.size() > 1
                                            if (hasMoreInCurrent || hasOtherPartitions) {
                                                if (searchNums >= limits.scanLimit()) {
                                                    result.addTruncationReason(MessageSearchResult.REASON_SCAN_LIMIT)
                                                } else {
                                                    result.addTruncationReason(MessageSearchResult.REASON_RETURN_LIMIT)
                                                }
                                                terminate = true
                                            }
                                        }
                                    }
                                }

                                if (partitionDone ||
                                    Option(records.nextOffsets().get(tp)).exists(_.offset() >= endOff)) {
                                    arrive.remove(tp)
                                    consumer.pause(Collections.singleton(tp))
                                }
                            }
                            if (arrive.isEmpty) {
                                terminate = true
                            }
                        }
                    }
                }
            }
        }, e => {
            log.error("searchBy time poll failed: {}", e.getClass.getSimpleName)
            if (isInterrupt(e)) {
                Thread.currentThread().interrupt()
            }
            val reason = sanitizeError(e)
            if (e.isInstanceOf[KafkaTimeoutException] || e.isInstanceOf[JavaTimeoutException]) {
                if (res.isEmpty && searchNums == 0 && result.getFailedPartitions.isEmpty) {
                    result.setFailed(true)
                    result.setErrorMessage(reason)
                } else {
                    result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
                    result.setErrorMessage(reason)
                }
            } else if (res.isEmpty && result.getFailedPartitions.isEmpty) {
                result.setFailed(true)
                result.setErrorMessage(reason)
            } else {
                result.addTruncationReason(MessageSearchResult.REASON_POLL_ERROR)
                result.setErrorMessage(reason)
            }
        }, props)

        result.setRecords(res)
        result.setSearchNum(searchNums)
        result.setResultBytes(accumulatedBytes)
        result
    }

    def searchBy(
        tp2o: util.Map[TopicPartition, Long]): util.Map[TopicPartition, ConsumerRecord[Array[Byte], Array[Byte]]] = {
        val res = new util.HashMap[TopicPartition, ConsumerRecord[Array[Byte], Array[Byte]]]()
        if (tp2o == null || tp2o.isEmpty) {
            return res
        }

        val timeoutMs = MessageSearchLimits.effectiveTimeoutMs(
            ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs())
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)

        val props = new Properties()
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, String.valueOf(Math.min(500, Math.max(1, tp2o.size()))))
        props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, String.valueOf(Math.max(1000L, timeoutMs)))

        withConsumerAndCatchError(consumer => {
            val pending = new util.HashSet[TopicPartition](tp2o.keySet())
            val endOffsets = consumer.endOffsets(pending, remainingDuration(deadlineNanos))
            val beginOffsets = consumer.beginningOffsets(pending, remainingDuration(deadlineNanos))
            pending.removeIf { tp =>
                val begin = beginOffsets.get(tp)
                val end = endOffsets.get(tp)
                begin == null || end == null || tp2o.get(tp) < begin || tp2o.get(tp) >= end
            }
            if (!pending.isEmpty) {
                consumer.assign(pending)
                pending.asScala.foreach(tp => consumer.seek(tp, tp2o.get(tp)))

                var remaining = remainingNanos(deadlineNanos)
                while (!pending.isEmpty && remaining > 0L) {
                    if (Thread.currentThread().isInterrupted) {
                        throw new InterruptException("Message offset search interrupted")
                    }
                    val records = consumer.poll(Duration.ofNanos(remaining))
                    val completed = new util.ArrayList[TopicPartition]()
                    pending.removeIf { tp =>
                        val batch = records.records(tp)
                        val requested = tp2o.get(tp)
                        if (!batch.isEmpty && batch.get(0).offset() == requested) {
                            res.put(tp, batch.get(0))
                        }
                        // Transaction markers advance the position without returning a user record.
                        val done = !batch.isEmpty || Option(records.nextOffsets().get(tp)).exists(_.offset() > requested)
                        if (done) {
                            completed.add(tp)
                        }
                        done
                    }
                    if (!completed.isEmpty && !pending.isEmpty) {
                        consumer.pause(completed)
                    }
                    remaining = remainingNanos(deadlineNanos)
                }
            }
        }, e => {
            log.error("searchBy offset failed: {}", e.getClass.getSimpleName)
            if (isInterrupt(e)) {
                Thread.currentThread().interrupt()
            }
            throw e
        }, props)
        res
    }

    private def resolveTimestampOffsets(admin: Admin, partitions: Seq[TopicPartition], timestamp: Long,
        deadlineNanos: Long, failed: mutable.Map[TopicPartition, String]): mutable.LinkedHashMap[TopicPartition, Long] = {
        val resolved = mutable.LinkedHashMap.empty[TopicPartition, Long]
        val needLatest = ArrayBuffer.empty[TopicPartition]
        val leftMs = remainingMillis(deadlineNanos)
        if (leftMs <= 0L) {
            partitions.foreach(tp => failed.put(tp, "Kafka 请求超时"))
            return resolved
        }

        val specs = partitions.map(tp => tp -> OffsetSpec.forTimestamp(timestamp)).toMap.asJava
        val listResult = admin.listOffsets(specs, new ListOffsetsOptions().timeoutMs(leftMs.toInt))

        partitions.foreach { tp =>
            val waitMs = remainingMillis(deadlineNanos)
            if (waitMs <= 0L) {
                failed.put(tp, "Kafka 请求超时")
            } else {
                try {
                    val info = listResult.partitionResult(tp).get(waitMs, TimeUnit.MILLISECONDS)
                    if (info != null && info.offset() != ListOffsetsResponse.UNKNOWN_OFFSET) {
                        resolved.put(tp, info.offset())
                    } else {
                        needLatest += tp
                    }
                } catch {
                    case ex: Throwable =>
                        if (isInterrupt(ex)) {
                            Thread.currentThread().interrupt()
                        }
                        failed.put(tp, sanitizeError(ex))
                }
            }
        }

        if (needLatest.nonEmpty) {
            val latestLeftMs = remainingMillis(deadlineNanos)
            if (latestLeftMs <= 0L) {
                needLatest.foreach(tp => failed.put(tp, "Kafka 请求超时"))
            } else {
                val latestSpecs = needLatest.map(tp => tp -> OffsetSpec.latest()).toMap.asJava
                val latestResult = admin.listOffsets(latestSpecs, new ListOffsetsOptions().timeoutMs(latestLeftMs.toInt))
                needLatest.foreach { tp =>
                    val waitMs = remainingMillis(deadlineNanos)
                    if (waitMs <= 0L) {
                        failed.put(tp, "Kafka 请求超时")
                    } else {
                        try {
                            val info = latestResult.partitionResult(tp).get(waitMs, TimeUnit.MILLISECONDS)
                            if (info != null) {
                                resolved.put(tp, info.offset())
                            } else {
                                failed.put(tp, "未能获取分区末端位点")
                            }
                        } catch {
                            case ex: Throwable =>
                                if (isInterrupt(ex)) {
                                    Thread.currentThread().interrupt()
                                }
                                failed.put(tp, sanitizeError(ex))
                        }
                    }
                }
            }
        }
        resolved
    }

    private def advanceCompletedPartitions(
        consumer: org.apache.kafka.clients.consumer.KafkaConsumer[Array[Byte], Array[Byte]],
        arrive: util.Set[TopicPartition],
        endOffTable: mutable.Map[TopicPartition, Long],
        nextOffsets: util.Map[TopicPartition, org.apache.kafka.clients.consumer.OffsetAndMetadata]
    ): Boolean = {
        if (nextOffsets == null || nextOffsets.isEmpty) {
            return false
        }
        var progressed = false
        val completed = new util.ArrayList[TopicPartition]()
        val iterator = arrive.iterator()
        while (iterator.hasNext) {
            val tp = iterator.next()
            val next = nextOffsets.get(tp)
            if (next != null) {
                progressed = true
                if (next.offset() >= endOffTable(tp)) {
                    iterator.remove()
                    completed.add(tp)
                }
            }
        }
        if (!completed.isEmpty) {
            consumer.pause(completed)
        }
        progressed
    }

    private def remainingNanos(deadlineNanos: Long): Long = deadlineNanos - System.nanoTime()

    private def remainingMillis(deadlineNanos: Long): Long = {
        val nanos = remainingNanos(deadlineNanos)
        if (nanos <= 0L) {
            0L
        } else {
            Math.max(1L, TimeUnit.NANOSECONDS.toMillis(nanos))
        }
    }

    private def remainingDuration(deadlineNanos: Long): Duration = {
        val nanos = remainingNanos(deadlineNanos)
        if (nanos <= 0L) {
            Duration.ZERO
        } else {
            Duration.ofNanos(nanos)
        }
    }

    private def isInterrupt(error: Throwable): Boolean = {
        var current = error
        while (current != null) {
            if (current.isInstanceOf[InterruptedException] || current.isInstanceOf[InterruptException]) {
                return true
            }
            current = current.getCause
        }
        false
    }

    private def sanitizeError(error: Throwable): String = {
        val cause = error match {
            case ex: ExecutionException if ex.getCause != null => ex.getCause
            case ex: CompletionException if ex.getCause != null => ex.getCause
            case other => other
        }
        cause match {
            case _: JavaTimeoutException | _: KafkaTimeoutException => "Kafka 请求超时"
            case _: InterruptedException | _: InterruptException => "查询已中断"
            case _: UnknownTopicOrPartitionException => "Topic 或分区不存在"
            case _: LeaderNotAvailableException | _: NotLeaderOrFollowerException => "分区 Leader 不可用"
            case other => KafkaAdminResults.reason(other)
        }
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
            log.error("sendSync failed: {}", e.getClass.getSimpleName)
            (false, "消息发送失败，请检查集群连接、权限及分区配置")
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
