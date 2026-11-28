#!/bin/bash

# MySQL runs this after the three schema imports on an empty volume.
provision_consolidated_users() {
    local auth_password catalog_password order_password
    auth_password=${MYSQL_AUTH_PASSWORD//\'/\'\'}
    catalog_password=${MYSQL_CATALOG_PASSWORD//\'/\'\'}
    order_password=${MYSQL_ORDER_PASSWORD//\'/\'\'}

    MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -uroot <<SQL
SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES';
CREATE USER 'sgu_auth_user'@'%' IDENTIFIED BY '$auth_password';
CREATE USER 'sgu_catalog_user'@'%' IDENTIFIED BY '$catalog_password';
CREATE USER 'sgu_order_user'@'%' IDENTIFIED BY '$order_password';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_auth.* TO 'sgu_auth_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_catalog.* TO 'sgu_catalog_user'@'%';
GRANT SELECT, INSERT, UPDATE, DELETE ON sgu_order.* TO 'sgu_order_user'@'%';
SQL
}
provision_consolidated_users
