SELECT '--- documents by source_type/status ---' AS t;
SELECT CONCAT(source_type,' | ',status,' | ',COUNT(*)) AS v FROM rq_document GROUP BY source_type,status;
SELECT '--- documents by doc_type/sensitivity ---' AS t;
SELECT CONCAT(doc_type,' | ',sensitivity,' | ',COUNT(*)) AS v FROM rq_document GROUP BY doc_type,sensitivity;
SELECT '--- docs summary ---' AS t;
SELECT CONCAT('docs=',COUNT(*),' avg_ver=',ROUND(AVG(current_version),2),' max_ver=',MAX(current_version)) AS v FROM rq_document;
SELECT '--- versions ---' AS t;
SELECT CONCAT('versions=',COUNT(*),' distinct_docs=',COUNT(DISTINCT document_id)) AS v FROM rq_document_version;
SELECT '--- chunks ---' AS t;
SELECT CONCAT('chunks=',COUNT(*),' docs=',COUNT(DISTINCT document_id),' avg_len=',ROUND(AVG(CHAR_LENGTH(text)),1),' max_len=',MAX(CHAR_LENGTH(text))) AS v FROM rq_chunk;
SELECT '--- chunks by chunk_type ---' AS t;
SELECT CONCAT(chunk_type,' | ',COUNT(*)) AS v FROM rq_chunk GROUP BY chunk_type ORDER BY 1;
SELECT '--- chunks by embedding_status ---' AS t;
SELECT CONCAT(embedding_status,' | ',COUNT(*)) AS v FROM rq_chunk GROUP BY embedding_status ORDER BY 1;
SELECT '--- stale chunk versions ---' AS t;
SELECT CONCAT('stale=',COUNT(*)) AS v FROM rq_chunk c JOIN rq_document d ON d.id=c.document_id WHERE c.version<>d.current_version;
SELECT '--- linkage counts ---' AS t;
SELECT CONCAT('page_index=',(SELECT COUNT(*) FROM rq_page_index)) AS v
UNION ALL SELECT CONCAT('doc_page_link=',(SELECT COUNT(*) FROM rq_doc_page_link))
UNION ALL SELECT CONCAT('doc_metric_link=',(SELECT COUNT(*) FROM rq_doc_metric_link))
UNION ALL SELECT CONCAT('metric=',(SELECT COUNT(*) FROM rq_metric))
UNION ALL SELECT CONCAT('metric_suggestion=',(SELECT COUNT(*) FROM rq_metric_suggestion))
UNION ALL SELECT CONCAT('doc_acl=',(SELECT COUNT(*) FROM rq_document_acl))
UNION ALL SELECT CONCAT('component_capability=',(SELECT COUNT(*) FROM rq_component_capability));
SELECT '--- tasks by type/status ---' AS t;
SELECT CONCAT(task_type,' | ',status,' | ',COUNT(*)) AS v FROM rq_task GROUP BY task_type,status ORDER BY 1;
SELECT '--- recent failed tasks ---' AS t;
SELECT CONCAT(id,' | ',task_type,' | ',biz_id,' | ',IFNULL(LEFT(last_error,90),'')) AS v FROM rq_task WHERE status='failed' ORDER BY id DESC LIMIT 8;
SELECT '--- jobs by type/status ---' AS t;
SELECT CONCAT(job_type,' | ',status,' | ',COUNT(*)) AS v FROM rq_job GROUP BY job_type,status ORDER BY 1;
