SELECT '--- rq_page_index cols ---' AS t;
SELECT CONCAT(COLUMN_NAME,' ',DATA_TYPE) AS v FROM information_schema.COLUMNS WHERE TABLE_SCHEMA='free_knowledge' AND TABLE_NAME='rq_page_index' ORDER BY ORDINAL_POSITION;
SELECT '--- page index rows ---' AS t;
SELECT CONCAT(page_id,' | ',page_name,' | ',last_indexed_at) AS v FROM rq_page_index;
SELECT '--- docs without chunks ---' AS t;
SELECT CONCAT('docs_without_chunks=',COUNT(*)) AS v FROM rq_document d WHERE NOT EXISTS (SELECT 1 FROM rq_chunk c WHERE c.document_id=d.id);
SELECT '--- chunk len histogram ---' AS t;
SELECT CONCAT(CASE WHEN l<120 THEN 'a:<120' WHEN l<300 THEN 'b:120-300' WHEN l<600 THEN 'c:300-600' WHEN l<800 THEN 'd:600-800' ELSE 'e:>800' END,' | ',COUNT(*)) AS v
FROM (SELECT CHAR_LENGTH(text) l FROM rq_chunk) t GROUP BY 1 ORDER BY 1;
SELECT '--- tiny chunks (<80) by type ---' AS t;
SELECT CONCAT(chunk_type,' | ',COUNT(*)) AS v FROM rq_chunk WHERE CHAR_LENGTH(text)<80 GROUP BY chunk_type ORDER BY 2 DESC;
SELECT '--- embedding none/pending by sensitivity ---' AS t;
SELECT CONCAT(IFNULL(d.sensitivity,'?'),' | ',c.embedding_status,' | ',COUNT(*)) AS v
FROM rq_chunk c JOIN rq_document d ON d.id=c.document_id WHERE c.embedding_status IN ('none','pending') GROUP BY d.sensitivity,c.embedding_status;
SELECT '--- metrics ---' AS t;
SELECT CONCAT(id,' | ',code,' | ',name,' | ',status) AS v FROM rq_metric LIMIT 15;
